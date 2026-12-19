package com.mortgee.al_mobile.ui.loan

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.network.ConversationMessageDto
import com.mortgee.al_mobile.data.network.ConversationMessagePageDto
import com.mortgee.al_mobile.data.network.ConversationMetadataDto
import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.network.model.MessagingContactDto
import com.mortgee.al_mobile.data.repository.ConversationSendOutcome
import com.mortgee.al_mobile.data.session.SessionAttempt
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.messaging.AuthorizedConversationSelection
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionState
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionViewModel
import com.mortgee.al_mobile.ui.messaging.ConfirmedSendReceipt
import com.mortgee.al_mobile.ui.messaging.ContactsStatus
import com.mortgee.al_mobile.ui.messaging.ConversationHistoryUiState
import com.mortgee.al_mobile.ui.messaging.ConversationHistoryViewModel
import com.mortgee.al_mobile.ui.messaging.ConversationSendViewModel
import com.mortgee.al_mobile.ui.messaging.ConversationStartUiState
import com.mortgee.al_mobile.ui.messaging.MessagingContactsUiState
import com.mortgee.al_mobile.ui.messaging.SendStatus
import com.mortgee.al_mobile.ui.messaging.StartStatus
import com.mortgee.al_mobile.ui.messaging.conversation.ConversationMessageComposerStatus
import com.mortgee.al_mobile.ui.messaging.conversation.ConversationThreadHistory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BorrowerConversationThreadConnectorTest {

    private val dispatcher = StandardTestDispatcher()
    private val key = SessionKey("borrower-1", 1L)
    private val renewedKey = SessionKey("borrower-1", 2L)
    private val otherBorrowerKey = SessionKey("borrower-2", 3L)
    private val appId = "app_100"
    private val conversationId = "conv_123"

    private val borrowerSession = SessionState.Authenticated(
        key = key,
        uid = key.uid,
        email = "borrower@example.test",
        role = BackendRole.BORROWER,
    )

    private val brokerContact = MessagingContactDto(
        uid = "broker-1",
        displayName = "Broker One",
        role = "broker",
        conversationType = ConversationType.BROKER.name,
    )

    private class FakeSessionOwner(initial: SessionState) : SessionOwner {
        val mutable = MutableStateFlow(initial)
        override val sessionState: StateFlow<SessionState> = mutable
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
        override suspend fun invalidateSession(): Boolean = true
        override suspend fun signOut(): Boolean = true
        override suspend fun isAttemptCurrent(attempt: SessionAttempt): Boolean = false
        override suspend fun cancelAttempt(attempt: SessionAttempt) = Unit
    }

    private lateinit var sessionOwner: FakeSessionOwner
    private lateinit var contactsLifecycle: BorrowerContactsLifecycleViewModel
    private lateinit var threadLifecycle: BorrowerConversationThreadLifecycleViewModel
    private lateinit var selectionViewModel: BorrowerConversationSelectionViewModel
    private lateinit var contactsFlow: MutableStateFlow<MessagingContactsUiState>
    private lateinit var loadedStatus: ApplicationStatusUiState.Loaded
    private lateinit var selection: ContactsSelection
    private lateinit var authorized: AuthorizedConversationSelection

    private var historyFetchCount = 0
    private var nextHistoryDeferred: CompletableDeferred<Result<ConversationMessagePageDto>>? = null
    private val sentBodies = mutableListOf<String>()
    private var nextSendDeferred: CompletableDeferred<ConversationSendOutcome>? = null
    private var nextSendOutcome: ConversationSendOutcome = ConversationSendOutcome.Confirmed(
        conversationId = conversationId,
        messageId = "msg-1",
        senderId = key.uid,
    )

    private lateinit var historyViewModel: ConversationHistoryViewModel
    private lateinit var sendViewModel: ConversationSendViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        sessionOwner = FakeSessionOwner(borrowerSession)
        contactsLifecycle = BorrowerContactsLifecycleViewModel(sessionOwner.sessionState)
        threadLifecycle = BorrowerConversationThreadLifecycleViewModel(sessionOwner.sessionState)
        contactsFlow = MutableStateFlow(
            MessagingContactsUiState(
                owner = key,
                applicationId = appId,
                status = ContactsStatus.Available(listOf(brokerContact)),
            ),
        )
        loadedStatus = ApplicationStatusUiState.Loaded(
            owner = key,
            rows = listOf(ApplicationStatusDto(applicationId = appId, lifecycleStatus = "SUBMITTED")),
        )
        selection = contactsLifecycle.openSelection(key, appId)!!
        selectionViewModel = BorrowerConversationSelectionViewModel(
            sessions = sessionOwner.sessionState,
            getMetadata = { _, id ->
                Result.success(
                    ConversationMetadataDto(
                        conversationId = id,
                        applicationId = appId,
                        conversationType = ConversationType.BROKER.name,
                        participantIds = listOf(key.uid, "broker-1"),
                        createdAt = "2026-01-01T00:00:00Z",
                        updatedAt = "2026-01-01T00:00:00Z",
                    ),
                )
            },
        )
        historyFetchCount = 0
        nextHistoryDeferred = null
        nextSendDeferred = null
        sentBodies.clear()
        historyViewModel = ConversationHistoryViewModel(
            sessions = sessionOwner.sessionState,
            fetch = { _, id, _, _ ->
                historyFetchCount++
                val deferred = nextHistoryDeferred
                if (deferred != null) {
                    nextHistoryDeferred = null
                    deferred.await()
                } else {
                    Result.success(ConversationMessagePageDto(conversationId = id, messages = emptyList()))
                }
            },
        )
        sendViewModel = ConversationSendViewModel(
            sessions = sessionOwner.sessionState,
            submit = { _, _, rawBody ->
                sentBodies.add(rawBody)
                val deferred = nextSendDeferred
                if (deferred != null) {
                    nextSendDeferred = null
                    deferred.await()
                } else {
                    nextSendOutcome
                }
            },
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun authorizeB1(routeId: Long = 1L): AuthorizedConversationSelection {
        val accepted = selectionViewModel.select(
            expectedKey = key,
            expectedAppId = appId,
            expectedType = ConversationType.BROKER,
            startState = ConversationStartUiState(
                key = key,
                appId = appId,
                chosenType = ConversationType.BROKER,
                status = StartStatus.Confirmed(routeId),
            ),
            contactsState = contactsFlow,
            consumeRoute = { _, _, _, _ -> conversationId },
        )
        assertTrue(accepted)
        dispatcher.scheduler.runCurrent()
        val state = selectionViewModel.state.value as BorrowerConversationSelectionState.Authorized
        authorized = state.selection
        return authorized
    }

    private fun openAndBeginThread(): ActiveBorrowerThread {
        val auth = authorizeB1()
        val opened = threadLifecycle.openThread(
            selection = selection,
            authorized = auth,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            contactsLifecycleViewModel = contactsLifecycle,
        )
        assertTrue(opened)
        val thread = threadLifecycle.activeThreadFor(selection)!!
        val begun = threadLifecycle.beginActiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            contactsLifecycleViewModel = contactsLifecycle,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        assertTrue(begun)
        dispatcher.scheduler.runCurrent()
        return thread
    }

    @Test
    fun openThread_requiresExactProductionOwnerTokenLoadedAppContactsAndB1Evidence() = runTest(dispatcher) {
        val auth = authorizeB1()

        // Missing SessionOwner (default null) -> rejected.
        assertFalse(
            threadLifecycle.openThread(
                selection = selection,
                authorized = auth,
                authenticatedState = borrowerSession,
                sessionOwner = null,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )

        // Stale contacts opening token -> rejected.
        val staleSelection = ContactsSelection(owner = key, applicationId = appId)
        assertFalse(
            threadLifecycle.openThread(
                selection = staleSelection,
                authorized = auth,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )

        // Unloaded app status -> rejected.
        assertFalse(
            threadLifecycle.openThread(
                selection = selection,
                authorized = auth,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = ApplicationStatusUiState.Loading(key),
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )

        // Mismatched conversationId against B1 Authorized -> rejected.
        assertFalse(
            threadLifecycle.openThread(
                selection = selection,
                authorized = auth.copy(conversationId = "other_conv"),
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )

        // Exact evidence -> accepted; contacts gate & B1 stay alive.
        assertTrue(
            threadLifecycle.openThread(
                selection = selection,
                authorized = auth,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )
        assertSame(selection, contactsLifecycle.gate.current)
        assertTrue(selectionViewModel.state.value is BorrowerConversationSelectionState.Authorized)
    }

    @Test
    fun beginActiveThread_opensHistoryAndSendOncePerGenerationAndSurvivesReinvocation() = runTest(dispatcher) {
        val thread = openAndBeginThread()
        assertEquals(1, historyFetchCount)
        assertTrue(historyViewModel.owns(thread.historyOwner))
        assertTrue(sendViewModel.owns(thread.sendOwner))

        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "  hello broker  ",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )

        // Re-invoking beginActiveThread for same openGeneration (config change) is a no-op.
        assertFalse(
            threadLifecycle.beginActiveThread(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(1, historyFetchCount)
        assertEquals("  hello broker  ", sendViewModel.state.value.draft)
    }

    @Test
    fun send_usesValidatedRawVmDraftAndBlocksWhenTokenOrOwnerBecomesStale() = runTest(dispatcher) {
        val thread = openAndBeginThread()

        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "  raw draft body  ",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()

        assertEquals(listOf("  raw draft body  "), sentBodies)

        // Switching to a new contacts selection token blocks all actions.
        contactsLifecycle.openSelection(key, appId)
        assertFalse(
            threadLifecycle.refreshHistory(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertFalse(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "blocked",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
    }

    @Test
    fun confirmedSend_triggersOneExactDeferredSameOwnerHistoryRefresh() = runTest(dispatcher) {
        val thread = openAndBeginThread()
        assertEquals(1, historyFetchCount)

        // Start a manual refresh that stays in-flight (Loading).
        val inFlight = CompletableDeferred<Result<ConversationMessagePageDto>>()
        nextHistoryDeferred = inFlight
        assertTrue(
            threadLifecycle.refreshHistory(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertEquals(2, historyFetchCount)
        assertTrue(historyViewModel.state.value is ConversationHistoryUiState.Loading)

        // Send confirms while history is still Loading.
        nextSendOutcome = ConversationSendOutcome.Confirmed(
            conversationId = conversationId,
            messageId = "msg-confirmed-1",
            senderId = key.uid,
        )
        threadLifecycle.updateDraft(
            thread = thread,
            draft = "hello",
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        threadLifecycle.send(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()

        // Sync while Loading records deferred refresh without double-fetching yet.
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        assertEquals(2, historyFetchCount)

        // Complete the in-flight load, then sync -> triggers exactly ONE deferred refresh.
        inFlight.complete(Result.success(ConversationMessagePageDto(conversationId, emptyList())))
        runCurrent()
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()
        assertEquals(3, historyFetchCount)

        // Repeated sync for same confirmed messageId does NOT trigger another refresh.
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()
        assertEquals(3, historyFetchCount)
    }

    @Test
    fun unconfirmedSend_refreshIsGetOnlyWithoutRepostOrAutoClear() = runTest(dispatcher) {
        val thread = openAndBeginThread()
        nextSendOutcome = ConversationSendOutcome.Unconfirmed

        threadLifecycle.updateDraft(
            thread = thread,
            draft = "ambiguous delivery",
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        threadLifecycle.send(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()

        assertEquals(SendStatus.Unconfirmed, sendViewModel.state.value.status)
        assertEquals(
            ConversationMessageComposerStatus.Unconfirmed,
            mapSendStatusToComposerStatus(sendViewModel.state.value.status),
        )
        assertEquals(1, sentBodies.size)

        // Attempting send while Unconfirmed is blocked (no repost).
        assertFalse(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(1, sentBodies.size)

        // Refresh returns a message with matching text: GET only, never auto-clears Unconfirmed.
        val matchingPage = CompletableDeferred<Result<ConversationMessagePageDto>>()
        nextHistoryDeferred = matchingPage
        assertTrue(
            threadLifecycle.refreshHistory(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        matchingPage.complete(
            Result.success(
                ConversationMessagePageDto(
                    conversationId = conversationId,
                    messages = listOf(
                        ConversationMessageDto(
                            messageId = "srv-1",
                            conversationId = conversationId,
                            senderId = key.uid,
                            message = "ambiguous delivery",
                            createdAt = "2026-01-01T00:01:00Z",
                        ),
                    ),
                ),
            ),
        )
        runCurrent()

        assertEquals(2, historyFetchCount)
        assertEquals(1, sentBodies.size)
        assertEquals(SendStatus.Unconfirmed, sendViewModel.state.value.status)
    }

    @Test
    fun dirtyDraftBack_promptsKeepEditingOrConfirmDiscardReturningToSameContacts() = runTest(dispatcher) {
        val thread = openAndBeginThread()

        threadLifecycle.updateDraft(
            thread = thread,
            draft = "unsent message",
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )

        // Back with dirty draft shows prompt and keeps thread alive.
        assertTrue(
            threadLifecycle.requestBack(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(threadLifecycle.showDiscardDraftDialog)
        val firstPrompt = threadLifecycle.activeDiscardDraftPrompt
        assertNotNull(firstPrompt)
        assertNotNull(threadLifecycle.activeThread)

        // Keep editing dismisses dialog and retains draft.
        assertTrue(threadLifecycle.keepEditingDraft(firstPrompt!!))
        assertFalse(threadLifecycle.showDiscardDraftDialog)
        assertEquals("unsent message", sendViewModel.state.value.draft)

        // Confirm discard leaves thread -> returns to same contacts selection.
        assertTrue(
            threadLifecycle.requestBack(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        val secondPrompt = threadLifecycle.activeDiscardDraftPrompt!!
        assertTrue(
            threadLifecycle.confirmDiscardAndLeave(
                prompt = secondPrompt,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )

        assertNull(threadLifecycle.activeThread)
        assertFalse(threadLifecycle.showDiscardDraftDialog)
        assertSame(selection, contactsLifecycle.gate.current)
        assertEquals(BorrowerConversationSelectionState.Idle, selectionViewModel.state.value)
        assertEquals(ConversationHistoryUiState.Initial, historyViewModel.state.value)
        assertNull(sendViewModel.state.value.owner)
    }

    @Test
    fun trueUserClose_preservesUnresolvedGuardAndOwnerLossOverridesPromptAndClears() = runTest(dispatcher) {
        val thread = openAndBeginThread()
        nextSendOutcome = ConversationSendOutcome.Unconfirmed

        threadLifecycle.updateDraft(
            thread = thread,
            draft = "pending check",
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        threadLifecycle.send(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()
        assertEquals(SendStatus.Unconfirmed, sendViewModel.state.value.status)

        // True user close calls open(key, null) -> preserves content-free unresolved guard.
        assertTrue(
            threadLifecycle.requestBack(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertNull(threadLifecycle.activeThread)
        assertNull(sendViewModel.state.value.owner)

        // Reopen same conversation under same borrower key -> Unconfirmed guard is restored.
        val reopenedAuth = authorizeB1(routeId = 2L)
        assertTrue(
            threadLifecycle.openThread(
                selection = selection,
                authorized = reopenedAuth,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )
        val reopenedThread = threadLifecycle.activeThreadFor(selection)!!
        assertTrue(
            threadLifecycle.beginActiveThread(
                thread = reopenedThread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertEquals(SendStatus.Unconfirmed, sendViewModel.state.value.status)

        // Sign-out / role loss overrides prompt and clears with open(null, null).
        sessionOwner.mutable.value = SessionState.SignedOut
        runCurrent()
        assertNull(threadLifecycle.activeThread)
        assertFalse(threadLifecycle.showDiscardDraftDialog)
        assertEquals(ConversationHistoryUiState.Initial, historyViewModel.state.value)
        assertNull(sendViewModel.state.value.owner)

        // Re-authenticating with renewed generation has no stale unresolved guard.
        val renewedSession = borrowerSession.copy(key = renewedKey)
        sessionOwner.mutable.value = renewedSession
        runCurrent()
        sendViewModel.open(renewedKey, conversationId)
        assertEquals(SendStatus.Idle, sendViewModel.state.value.status)

        // Non-borrower role loss while dirty-draft prompt is open overrides prompt and clears.
        sessionOwner.mutable.value = borrowerSession.copy(key = otherBorrowerKey, uid = otherBorrowerKey.uid)
        runCurrent()
        val otherContacts = MessagingContactsUiState(
            owner = otherBorrowerKey,
            applicationId = appId,
            status = ContactsStatus.Available(listOf(brokerContact)),
        )
        contactsFlow.value = otherContacts
        val otherLoaded = ApplicationStatusUiState.Loaded(
            owner = otherBorrowerKey,
            rows = listOf(ApplicationStatusDto(applicationId = appId, lifecycleStatus = "SUBMITTED")),
        )
        val otherSelection = contactsLifecycle.openSelection(otherBorrowerKey, appId)!!
        val otherSelectionVm = BorrowerConversationSelectionViewModel(
            sessions = sessionOwner.sessionState,
            getMetadata = { _, id ->
                Result.success(
                    ConversationMetadataDto(
                        conversationId = id,
                        applicationId = appId,
                        conversationType = ConversationType.BROKER.name,
                        participantIds = listOf(otherBorrowerKey.uid, "broker-1"),
                        createdAt = "2026-01-01T00:00:00Z",
                        updatedAt = "2026-01-01T00:00:00Z",
                    ),
                )
            },
        )
        assertTrue(
            otherSelectionVm.select(
                expectedKey = otherBorrowerKey,
                expectedAppId = appId,
                expectedType = ConversationType.BROKER,
                startState = ConversationStartUiState(
                    key = otherBorrowerKey,
                    appId = appId,
                    chosenType = ConversationType.BROKER,
                    status = StartStatus.Confirmed(3L),
                ),
                contactsState = contactsFlow,
                consumeRoute = { _, _, _, _ -> conversationId },
            ),
        )
        runCurrent()
        val otherAuth = (otherSelectionVm.state.value as BorrowerConversationSelectionState.Authorized).selection
        val otherBorrowerSession = borrowerSession.copy(key = otherBorrowerKey, uid = otherBorrowerKey.uid)
        assertTrue(
            threadLifecycle.openThread(
                selection = otherSelection,
                authorized = otherAuth,
                authenticatedState = otherBorrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = otherBorrowerKey,
                statusState = otherLoaded,
                contactsState = otherContacts,
                selectionViewModel = otherSelectionVm,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )
        val otherThread = threadLifecycle.activeThreadFor(otherSelection)!!
        assertTrue(
            threadLifecycle.beginActiveThread(
                thread = otherThread,
                authenticatedState = otherBorrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = otherBorrowerKey,
                statusState = otherLoaded,
                contactsState = otherContacts,
                selectionViewModel = otherSelectionVm,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        threadLifecycle.updateDraft(
            thread = otherThread,
            draft = "dirty before role loss",
            authenticatedState = otherBorrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = otherBorrowerKey,
            statusState = otherLoaded,
            contactsState = otherContacts,
            selectionViewModel = otherSelectionVm,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        assertTrue(
            threadLifecycle.requestBack(
                thread = otherThread,
                authenticatedState = otherBorrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = otherBorrowerKey,
                statusState = otherLoaded,
                contactsState = otherContacts,
                selectionViewModel = otherSelectionVm,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(threadLifecycle.showDiscardDraftDialog)

        // Role changes to BROKER -> overrides discard prompt and clears immediately.
        sessionOwner.mutable.value = otherBorrowerSession.copy(role = BackendRole.BROKER)
        runCurrent()
        assertNull(threadLifecycle.activeThread)
        assertFalse(threadLifecycle.showDiscardDraftDialog)
        assertEquals(ConversationHistoryUiState.Initial, historyViewModel.state.value)
        assertNull(sendViewModel.state.value.owner)
    }

    @Test
    fun back_whileSending_doesNothingAndDoesNotCancelOrDiscardOrResubmit() = runTest(dispatcher) {
        val thread = openAndBeginThread()
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "in flight message",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )

        val inFlightSend = CompletableDeferred<ConversationSendOutcome>()
        nextSendDeferred = inFlightSend
        assertTrue(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertEquals(SendStatus.Sending, sendViewModel.state.value.status)
        assertEquals(listOf("in flight message"), sentBodies)

        // Ordinary Back while exact current SendStatus.Sending does nothing.
        assertFalse(
            threadLifecycle.requestBack(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(thread, threadLifecycle.activeThread)
        assertFalse(threadLifecycle.showDiscardDraftDialog)
        assertNull(threadLifecycle.activeDiscardDraftPrompt)
        assertEquals(SendStatus.Sending, sendViewModel.state.value.status)
        assertTrue(sendViewModel.owns(thread.sendOwner))
        assertTrue(historyViewModel.owns(thread.historyOwner))
        assertEquals(1, sentBodies.size)

        // Completing the in-flight send succeeds cleanly with no extra submission, then Back closes.
        inFlightSend.complete(
            ConversationSendOutcome.Confirmed(
                conversationId = conversationId,
                messageId = "msg-sending-done",
                senderId = key.uid,
            ),
        )
        runCurrent()
        assertEquals(SendStatus.Confirmed("msg-sending-done"), sendViewModel.state.value.status)
        assertEquals("", sendViewModel.state.value.draft)
        assertEquals(1, sentBodies.size)

        assertTrue(
            threadLifecycle.requestBack(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertNull(threadLifecycle.activeThread)
        assertEquals(1, sentBodies.size)
    }

    @Test
    fun whitespaceOnlyDraft_backPromptsAndAllowsKeepOrDiscardWithoutSubmissions() = runTest(dispatcher) {
        val thread = openAndBeginThread()
        val rawWhitespace = "   \t\n  "
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = rawWhitespace,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )

        assertTrue(
            threadLifecycle.requestBack(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(threadLifecycle.showDiscardDraftDialog)
        val prompt1 = threadLifecycle.activeDiscardDraftPrompt!!
        assertEquals(thread, threadLifecycle.activeThread)
        assertEquals(rawWhitespace, sendViewModel.state.value.draft)
        assertTrue(sentBodies.isEmpty())

        assertTrue(threadLifecycle.keepEditingDraft(prompt1))
        assertFalse(threadLifecycle.showDiscardDraftDialog)
        assertEquals(rawWhitespace, sendViewModel.state.value.draft)

        assertTrue(
            threadLifecycle.requestBack(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        val prompt2 = threadLifecycle.activeDiscardDraftPrompt!!
        assertTrue(prompt2.promptGeneration > prompt1.promptGeneration)

        assertTrue(
            threadLifecycle.confirmDiscardAndLeave(
                prompt = prompt2,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertNull(threadLifecycle.activeThread)
        assertFalse(threadLifecycle.showDiscardDraftDialog)
        assertTrue(sentBodies.isEmpty())
    }

    @Test
    fun staleBack_beforeAndAfterOpeningOrScopeChange_isIgnored() = runTest(dispatcher) {
        val auth = authorizeB1(routeId = 10L)
        assertTrue(
            threadLifecycle.openThread(
                selection = selection,
                authorized = auth,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )
        val thread1 = threadLifecycle.activeThreadFor(selection)!!

        // Before beginActiveThread (history/send not yet owned), Back is ignored.
        assertFalse(
            threadLifecycle.requestBack(
                thread = thread1,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(thread1, threadLifecycle.activeThread)

        // Begin thread1 and verify a mismatched generation/token Back is ignored.
        assertTrue(
            threadLifecycle.beginActiveThread(
                thread = thread1,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertFalse(
            threadLifecycle.requestBack(
                thread = thread1.copy(openGeneration = thread1.openGeneration + 99L),
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(thread1, threadLifecycle.activeThread)

        // Close thread1 cleanly, then reopen same owner + same conversation as thread2.
        assertTrue(
            threadLifecycle.requestBack(
                thread = thread1,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertNull(threadLifecycle.activeThread)

        val auth2 = authorizeB1(routeId = 11L)
        assertTrue(
            threadLifecycle.openThread(
                selection = selection,
                authorized = auth2,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )
        val thread2 = threadLifecycle.activeThreadFor(selection)!!
        assertTrue(thread2.openGeneration > thread1.openGeneration)
        assertTrue(
            threadLifecycle.beginActiveThread(
                thread = thread2,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()

        // After reopen, stale Back captured from thread1 is ignored and leaves thread2 alive.
        assertFalse(
            threadLifecycle.requestBack(
                thread = thread1,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(thread2, threadLifecycle.activeThread)

        // Stale contacts selection token blocks Back without closing or clearing B1.
        contactsLifecycle.openSelection(key, appId)
        assertFalse(
            threadLifecycle.requestBack(
                thread = thread2,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(thread2, threadLifecycle.activeThread)
        assertTrue(selectionViewModel.state.value is BorrowerConversationSelectionState.Authorized)
    }

    @Test
    fun staleKeepAndDiscardCallbacks_underNewerPromptSameOpeningAndReopen_cannotHideOrClose() = runTest(dispatcher) {
        val thread1 = openAndBeginThread()
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread1,
                draft = "draft A",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )

        // Prompt 1 -> dismissed -> Prompt 2 in same opening.
        assertTrue(
            threadLifecycle.requestBack(
                thread = thread1,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        val prompt1 = threadLifecycle.activeDiscardDraftPrompt!!
        assertTrue(threadLifecycle.keepEditingDraft(prompt1))
        assertFalse(threadLifecycle.showDiscardDraftDialog)

        assertTrue(
            threadLifecycle.requestBack(
                thread = thread1,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        val prompt2 = threadLifecycle.activeDiscardDraftPrompt!!
        assertTrue(prompt2.promptGeneration > prompt1.promptGeneration)

        // Stale Keep Editing and Discard from prompt1 cannot hide prompt2 or close thread1.
        assertFalse(threadLifecycle.keepEditingDraft(prompt1))
        assertEquals(prompt2, threadLifecycle.activeDiscardDraftPrompt)
        assertEquals(thread1, threadLifecycle.activeThread)

        assertFalse(
            threadLifecycle.confirmDiscardAndLeave(
                prompt = prompt1,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(prompt2, threadLifecycle.activeDiscardDraftPrompt)
        assertEquals(thread1, threadLifecycle.activeThread)

        // Exact current Keep Editing works; stale Discard for dismissed prompt2 cannot close.
        assertTrue(threadLifecycle.keepEditingDraft(prompt2))
        assertFalse(threadLifecycle.showDiscardDraftDialog)
        assertFalse(
            threadLifecycle.confirmDiscardAndLeave(
                prompt = prompt2,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(thread1, threadLifecycle.activeThread)

        // Close thread1 via prompt3, then reopen same owner + same conversation as thread2 with prompt4.
        assertTrue(
            threadLifecycle.requestBack(
                thread = thread1,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        val prompt3 = threadLifecycle.activeDiscardDraftPrompt!!
        assertTrue(
            threadLifecycle.confirmDiscardAndLeave(
                prompt = prompt3,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertNull(threadLifecycle.activeThread)

        val reopenedAuth = authorizeB1(routeId = 20L)
        assertTrue(
            threadLifecycle.openThread(
                selection = selection,
                authorized = reopenedAuth,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )
        val thread2 = threadLifecycle.activeThreadFor(selection)!!
        assertTrue(
            threadLifecycle.beginActiveThread(
                thread = thread2,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread2,
                draft = "draft B",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(
            threadLifecycle.requestBack(
                thread = thread2,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        val prompt4 = threadLifecycle.activeDiscardDraftPrompt!!

        // Stale Keep Editing and Discard from thread1/prompt3 cannot hide prompt4 or close thread2.
        assertFalse(threadLifecycle.keepEditingDraft(prompt3))
        assertEquals(prompt4, threadLifecycle.activeDiscardDraftPrompt)
        assertEquals(thread2, threadLifecycle.activeThread)

        assertFalse(
            threadLifecycle.confirmDiscardAndLeave(
                prompt = prompt3,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(prompt4, threadLifecycle.activeDiscardDraftPrompt)
        assertEquals(thread2, threadLifecycle.activeThread)

        // Exact current Discard for prompt4 closes thread2 with no submissions.
        assertTrue(
            threadLifecycle.confirmDiscardAndLeave(
                prompt = prompt4,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertNull(threadLifecycle.activeThread)
        assertFalse(threadLifecycle.showDiscardDraftDialog)
        assertTrue(sentBodies.isEmpty())
    }

    @Test
    fun confirmDiscardAndLeave_rechecksLiveScopeAndNonSendingAndPreservesUnresolvedGuard() = runTest(dispatcher) {
        val thread = openAndBeginThread()
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "pending draft",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(
            threadLifecycle.requestBack(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        val prompt = threadLifecycle.activeDiscardDraftPrompt!!

        // Invalid live scope blocks confirmDiscardAndLeave before closing.
        assertFalse(
            threadLifecycle.confirmDiscardAndLeave(
                prompt = prompt,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = ApplicationStatusUiState.Loading(key),
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(thread, threadLifecycle.activeThread)
        assertEquals(prompt, threadLifecycle.activeDiscardDraftPrompt)

        // Transition to Sending while prompt is open: confirmDiscardAndLeave must not close or cancel.
        val inFlightSend = CompletableDeferred<ConversationSendOutcome>()
        nextSendDeferred = inFlightSend
        assertTrue(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertEquals(SendStatus.Sending, sendViewModel.state.value.status)

        assertFalse(
            threadLifecycle.confirmDiscardAndLeave(
                prompt = prompt,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(thread, threadLifecycle.activeThread)
        assertFalse(threadLifecycle.showDiscardDraftDialog)
        assertEquals(SendStatus.Sending, sendViewModel.state.value.status)
        assertEquals(1, sentBodies.size)

        // Complete as Unconfirmed -> ordinary Back closes and preserves same-session unresolved guard.
        inFlightSend.complete(ConversationSendOutcome.Unconfirmed)
        runCurrent()
        assertEquals(SendStatus.Unconfirmed, sendViewModel.state.value.status)
        assertTrue(
            threadLifecycle.requestBack(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertNull(threadLifecycle.activeThread)
        assertNull(sendViewModel.state.value.owner)
        assertEquals(1, sentBodies.size)

        // Reopen same owner + same conversation -> Unconfirmed guard is preserved with no resend.
        val reopenedAuth = authorizeB1(routeId = 30L)
        assertTrue(
            threadLifecycle.openThread(
                selection = selection,
                authorized = reopenedAuth,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
            ),
        )
        val reopenedThread = threadLifecycle.activeThreadFor(selection)!!
        assertTrue(
            threadLifecycle.beginActiveThread(
                thread = reopenedThread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertEquals(SendStatus.Unconfirmed, sendViewModel.state.value.status)
        assertEquals(1, sentBodies.size)
    }

    @Test
    fun confirmedSend_editedBeforeObserve_stillTriggersOneExactPostConfirmedRefresh() = runTest(dispatcher) {
        val thread = openAndBeginThread()
        assertEquals(1, historyFetchCount)

        nextSendOutcome = ConversationSendOutcome.Confirmed(
            conversationId = conversationId,
            messageId = "msg-edit-before-observe",
            senderId = key.uid,
        )
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "first message",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()

        val expectedReceipt = ConfirmedSendReceipt(thread.sendOwner, "msg-edit-before-observe")
        assertEquals(expectedReceipt, sendViewModel.pendingConfirmedReceipt.value)

        // User edits draft BEFORE syncLiveThread observes the confirmed status.
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "follow up draft",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(SendStatus.Idle, sendViewModel.state.value.status)
        assertEquals(expectedReceipt, sendViewModel.pendingConfirmedReceipt.value)
        assertEquals(
            ConversationThreadHistory.Loading,
            mapHistoryToThreadHistory(thread, historyViewModel.state.value, hasPendingConfirmedReceipt = true),
        )
        assertEquals(
            ConversationMessageComposerStatus.Ready,
            mapSendStatusToComposerStatus(sendViewModel.state.value.status),
        )

        // syncLiveThread still triggers exactly ONE post-confirmed GET and acknowledges the receipt.
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()
        assertEquals(2, historyFetchCount)
        assertNull(sendViewModel.pendingConfirmedReceipt.value)
        assertEquals(listOf("first message"), sentBodies)

        // Config-recreation re-entry and repeated sync do NOT duplicate the GET.
        assertFalse(
            threadLifecycle.beginActiveThread(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                contactsLifecycleViewModel = contactsLifecycle,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()
        assertEquals(2, historyFetchCount)
        assertEquals(listOf("first message"), sentBodies)
    }

    @Test
    fun historyLoading_blocksSecondSendUntilFirstAccepted_thenSecondConfirmationGetsDistinctRefresh() = runTest(dispatcher) {
        val thread = openAndBeginThread()
        assertEquals(1, historyFetchCount)

        // Put history in Loading state.
        val inFlight1 = CompletableDeferred<Result<ConversationMessagePageDto>>()
        nextHistoryDeferred = inFlight1
        assertTrue(
            threadLifecycle.refreshHistory(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertEquals(2, historyFetchCount)
        assertTrue(historyViewModel.state.value is ConversationHistoryUiState.Loading)

        // First send confirms while history is Loading.
        nextSendOutcome = ConversationSendOutcome.Confirmed(
            conversationId = conversationId,
            messageId = "msg-first",
            senderId = key.uid,
        )
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "first",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()

        val receipt1 = ConfirmedSendReceipt(thread.sendOwner, "msg-first")
        assertEquals(receipt1, sendViewModel.pendingConfirmedReceipt.value)

        // Sync while Loading does NOT refresh or clear receipt.
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        assertEquals(2, historyFetchCount)
        assertEquals(receipt1, sendViewModel.pendingConfirmedReceipt.value)

        // Manual refresh while Loading does NOT auto-clear receipt.
        assertTrue(
            threadLifecycle.refreshHistory(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertEquals(2, historyFetchCount)
        assertEquals(receipt1, sendViewModel.pendingConfirmedReceipt.value)

        // User edits draft and attempts a second send: blocked both at connector and authoritative VM boundary.
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "second",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertFalse(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        sendViewModel.send()
        runCurrent()
        assertEquals(listOf("first"), sentBodies)
        assertEquals(receipt1, sendViewModel.pendingConfirmedReceipt.value)

        // Complete first in-flight GET -> sync triggers GET #3 (held in-flight) and acknowledges receipt1.
        inFlight1.complete(Result.success(ConversationMessagePageDto(conversationId, emptyList())))
        runCurrent()
        val inFlight2 = CompletableDeferred<Result<ConversationMessagePageDto>>()
        nextHistoryDeferred = inFlight2
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()
        assertEquals(3, historyFetchCount)
        assertNull(sendViewModel.pendingConfirmedReceipt.value)
        assertTrue(historyViewModel.state.value is ConversationHistoryUiState.Loading)

        // Now second send is permitted and confirms msg-second while GET #3 is Loading.
        nextSendOutcome = ConversationSendOutcome.Confirmed(
            conversationId = conversationId,
            messageId = "msg-second",
            senderId = key.uid,
        )
        assertTrue(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        val receipt2 = ConfirmedSendReceipt(thread.sendOwner, "msg-second")
        assertEquals(listOf("first", "second"), sentBodies)
        assertEquals(receipt2, sendViewModel.pendingConfirmedReceipt.value)

        // Sync while GET #3 is still Loading keeps receipt2 pending.
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        assertEquals(3, historyFetchCount)
        assertEquals(receipt2, sendViewModel.pendingConfirmedReceipt.value)

        // Complete GET #3 -> sync triggers distinct GET #4 and acknowledges receipt2.
        inFlight2.complete(Result.success(ConversationMessagePageDto(conversationId, emptyList())))
        runCurrent()
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()
        assertEquals(4, historyFetchCount)
        assertNull(sendViewModel.pendingConfirmedReceipt.value)
        assertEquals(listOf("first", "second"), sentBodies)
    }

    @Test
    fun staleOlderAckAndStaleRecapture_cannotClearCurrentReceipt_andOwnerLossClears() = runTest(dispatcher) {
        val thread = openAndBeginThread()
        assertEquals(1, historyFetchCount)

        // First confirmed send + acceptance.
        nextSendOutcome = ConversationSendOutcome.Confirmed(
            conversationId = conversationId,
            messageId = "msg-1",
            senderId = key.uid,
        )
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "one",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        val receipt1 = sendViewModel.pendingConfirmedReceipt.value!!
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()
        assertEquals(2, historyFetchCount)
        assertNull(sendViewModel.pendingConfirmedReceipt.value)

        // Second confirmed send while history is Loading.
        val inFlight = CompletableDeferred<Result<ConversationMessagePageDto>>()
        nextHistoryDeferred = inFlight
        assertTrue(
            threadLifecycle.refreshHistory(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertEquals(3, historyFetchCount)

        nextSendOutcome = ConversationSendOutcome.Confirmed(
            conversationId = conversationId,
            messageId = "msg-2",
            senderId = key.uid,
        )
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "two",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        val receipt2 = sendViewModel.pendingConfirmedReceipt.value!!
        assertEquals("msg-2", receipt2.messageId)

        // Stale older ack for receipt1 cannot clear receipt2.
        assertFalse(sendViewModel.acknowledgeConfirmedReceipt(receipt1))
        assertEquals(receipt2, sendViewModel.pendingConfirmedReceipt.value)

        // Complete in-flight load, then stale sync with mismatched openGeneration cannot clear or refresh.
        inFlight.complete(Result.success(ConversationMessagePageDto(conversationId, emptyList())))
        runCurrent()
        threadLifecycle.syncLiveThread(
            thread = thread.copy(openGeneration = thread.openGeneration + 99L),
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()
        assertEquals(3, historyFetchCount)
        assertEquals(receipt2, sendViewModel.pendingConfirmedReceipt.value)

        // Exact current sync accepts GET #4 and acknowledges receipt2.
        threadLifecycle.syncLiveThread(
            thread = thread,
            authenticatedState = borrowerSession,
            sessionOwner = sessionOwner,
            contactsGate = contactsLifecycle.gate,
            statusOpenOwner = key,
            statusState = loadedStatus,
            contactsState = contactsFlow.value,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
        runCurrent()
        assertEquals(4, historyFetchCount)
        assertNull(sendViewModel.pendingConfirmedReceipt.value)

        // Real owner loss clears any pending receipt with no extra refresh or resend.
        val inFlight2 = CompletableDeferred<Result<ConversationMessagePageDto>>()
        nextHistoryDeferred = inFlight2
        assertTrue(
            threadLifecycle.refreshHistory(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertEquals(5, historyFetchCount)

        nextSendOutcome = ConversationSendOutcome.Confirmed(
            conversationId = conversationId,
            messageId = "msg-3",
            senderId = key.uid,
        )
        assertTrue(
            threadLifecycle.updateDraft(
                thread = thread,
                draft = "three",
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        assertTrue(
            threadLifecycle.send(
                thread = thread,
                authenticatedState = borrowerSession,
                sessionOwner = sessionOwner,
                contactsGate = contactsLifecycle.gate,
                statusOpenOwner = key,
                statusState = loadedStatus,
                contactsState = contactsFlow.value,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            ),
        )
        runCurrent()
        assertEquals(ConfirmedSendReceipt(thread.sendOwner, "msg-3"), sendViewModel.pendingConfirmedReceipt.value)

        sessionOwner.mutable.value = SessionState.SignedOut
        runCurrent()
        assertNull(threadLifecycle.activeThread)
        assertNull(sendViewModel.pendingConfirmedReceipt.value)
        assertEquals(5, historyFetchCount)
        assertEquals(listOf("one", "two", "three"), sentBodies)
    }
}
