package com.mortgee.al_mobile.ui.messaging

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ConversationMetadataDto
import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.network.ConversationType.BROKER
import com.mortgee.al_mobile.data.network.ConversationType.UNDERWRITER
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.network.model.MessagingContactDto
import com.mortgee.al_mobile.data.repository.ConversationStartOutcome
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class BorrowerConversationSelectionViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val key = SessionKey("borrower-1", 1L)
    private val renewedKey = key.copy(generation = 2L)
    private val otherKey = SessionKey("borrower-2", 3L)
    private val appId = "app_100"
    private val otherAppId = "app_200"
    private val conversationId = "conv_abc_123"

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
        conversationType = "BROKER",
    )
    private val underwriterContact = MessagingContactDto(
        uid = "underwriter-1",
        displayName = "Underwriter One",
        role = "underwriter",
        conversationType = "UNDERWRITER",
    )

    private class MetadataCall(
        val key: SessionKey,
        val conversationId: String,
        val reply: Continuation<Result<ConversationMetadataDto>>,
    )

    private lateinit var sessions: MutableStateFlow<SessionState>
    private lateinit var contacts: MutableStateFlow<MessagingContactsUiState>
    private val metadataCalls = mutableListOf<MetadataCall>()
    private lateinit var vm: BorrowerConversationSelectionViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        sessions = MutableStateFlow<SessionState>(borrowerSession)
        contacts = MutableStateFlow(
            MessagingContactsUiState(
                owner = key,
                applicationId = appId,
                status = ContactsStatus.Available(listOf(brokerContact, underwriterContact)),
            ),
        )
        metadataCalls.clear()
        vm = BorrowerConversationSelectionViewModel(sessions) { sessionKey, id ->
            // Non-cooperative suspension so tests can deliver late callbacks after cancel/close.
            suspendCoroutine { metadataCalls += MetadataCall(sessionKey, id, it) }
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun confirmedStartState(
        sessionKey: SessionKey = key,
        applicationId: String = appId,
        type: ConversationType = BROKER,
        routeId: Long = 1L,
    ) = ConversationStartUiState(
        key = sessionKey,
        appId = applicationId,
        chosenType = type,
        status = StartStatus.Confirmed(routeId),
    )

    private fun validMetadata(
        id: String = conversationId,
        applicationId: String = appId,
        type: String = BROKER.name,
        participants: List<String> = listOf(key.uid, brokerContact.uid),
    ) = ConversationMetadataDto(
        conversationId = id,
        applicationId = applicationId,
        conversationType = type,
        participantIds = participants,
        createdAt = "2026-12-16T10:00:00Z",
        updatedAt = "2026-12-16T10:05:00Z",
        lastMessage = "PRIVATE_SENSITIVE_MESSAGE_BODY",
        lastMessageSenderId = brokerContact.uid,
        lastMessageAt = "2026-12-16T10:05:00Z",
    )

    private fun httpError(code: Int): HttpException = HttpException(
        Response.error<ConversationMetadataDto>(
            code,
            "{}".toResponseBody("application/json".toMediaType()),
        ),
    )

    @Test
    fun provenSuccessWithRealStartVmConsumesOnceAndRedactsState() = runTest(dispatcher) {
        val startVm = ConversationStartViewModel { _, _, _ ->
            ConversationStartOutcome.Confirmed(conversationId)
        }
        startVm.open(key, appId)
        startVm.activate(key, appId, listOf(BROKER), BROKER)
        runCurrent()
        val routeId = (startVm.state.value.status as StartStatus.Confirmed).routeId

        assertTrue(vm.select(key, appId, BROKER, startVm, contacts))
        assertEquals(BorrowerConversationSelectionState.Loading, vm.state.value)
        // One-shot route is already consumed from StartViewModel.
        assertEquals(StartStatus.Idle, startVm.state.value.status)
        assertNull(startVm.consumeRoute(key, appId, BROKER, routeId))

        // Duplicate call while Loading must not consume or launch a second GET.
        assertFalse(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = routeId), contacts) { _, _, _, _ ->
                error("Should not consume while Loading")
            },
        )

        runCurrent()
        assertEquals(1, metadataCalls.size)
        assertEquals(key, metadataCalls.single().key)
        assertEquals(conversationId, metadataCalls.single().conversationId)

        metadataCalls.single().reply.resume(Result.success(validMetadata()))
        runCurrent()

        val authorized = vm.state.value as BorrowerConversationSelectionState.Authorized
        assertEquals(
            AuthorizedConversationSelection(
                key = key,
                applicationId = appId,
                conversationType = BROKER,
                conversationId = conversationId,
            ),
            authorized.selection,
        )

        // State and selection toString must stay redacted and never leak private content or IDs.
        val rendered = "${authorized} ${authorized.selection}"
        assertFalse(rendered.contains(conversationId))
        assertFalse(rendered.contains(appId))
        assertFalse(rendered.contains(key.uid))
        assertFalse(rendered.contains("PRIVATE_SENSITIVE_MESSAGE_BODY"))

        // Replaying the same routeId while Authorized or after close is rejected without GET.
        var duplicateConsumeCalls = 0
        assertFalse(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = routeId), contacts) { _, _, _, _ ->
                duplicateConsumeCalls++
                conversationId
            },
        )
        vm.close(key, appId, BROKER)
        assertEquals(BorrowerConversationSelectionState.Idle, vm.state.value)

        assertFalse(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = routeId), contacts) { _, _, _, _ ->
                duplicateConsumeCalls++
                conversationId
            },
        )
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)
        assertEquals(0, duplicateConsumeCalls)
        assertEquals(1, metadataCalls.size)
    }

    @Test
    fun reservesBeforeConsumeBlocksReentrantSelectAndDeniesArbitraryIds() = runTest(dispatcher) {
        var reentrantAccepted: Boolean? = null
        var consumeCalls = 0

        assertTrue(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 1L), contacts) { k, a, t, r ->
                consumeCalls++
                reentrantAccepted = vm.select(k, a, t, confirmedStartState(routeId = r + 1), contacts) { _, _, _, _ ->
                    consumeCalls++
                    "conv_reentrant"
                }
                conversationId
            },
        )
        assertEquals(false, reentrantAccepted)
        assertEquals(1, consumeCalls)
        runCurrent()
        assertEquals(1, metadataCalls.size)
        vm.close()

        // Arbitrary/malformed conversation ID from consume callback is denied without GET.
        assertFalse(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 2L), contacts) { _, _, _, _ ->
                "../arbitrary/path"
            },
        )
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)
        assertEquals(1, metadataCalls.size)
    }

    @Test
    fun subjectMismatchRoleMismatchAndGenerationMismatchAreDeniedBeforeConsume() = runTest(dispatcher) {
        var consumeCalls = 0
        val consume: (SessionKey, String, ConversationType, Long) -> String? = { _, _, _, _ ->
            consumeCalls++
            conversationId
        }

        // Wrong UID
        assertFalse(vm.select(otherKey, appId, BROKER, confirmedStartState(sessionKey = otherKey), contacts, consume))
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        // Wrong generation
        assertFalse(vm.select(renewedKey, appId, BROKER, confirmedStartState(sessionKey = renewedKey), contacts, consume))
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        // Non-borrower role
        sessions.value = borrowerSession.copy(role = BackendRole.BROKER)
        runCurrent()
        assertFalse(vm.select(key, appId, BROKER, confirmedStartState(), contacts, consume))
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        // Signed out
        sessions.value = SessionState.SignedOut
        runCurrent()
        assertFalse(vm.select(key, appId, BROKER, confirmedStartState(), contacts, consume))
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        assertEquals(0, consumeCalls)
        assertTrue(metadataCalls.isEmpty())
    }

    @Test
    fun contactsAuthorityRequiresAvailableExactTypeNeverInferredFromRoleLabel() = runTest(dispatcher) {
        var consumeCalls = 0
        val consume: (SessionKey, String, ConversationType, Long) -> String? = { _, _, _, _ ->
            consumeCalls++
            conversationId
        }

        // Role says "broker" but conversationType is not "BROKER" -> must be Denied.
        contacts.value = MessagingContactsUiState(
            owner = key,
            applicationId = appId,
            status = ContactsStatus.Available(
                listOf(
                    MessagingContactDto("b1", "Broker", role = "broker", conversationType = "UNKNOWN"),
                    MessagingContactDto("b2", "Broker", role = "broker", conversationType = "UNDERWRITER"),
                ),
            ),
        )
        assertFalse(vm.select(key, appId, BROKER, confirmedStartState(), contacts, consume))
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        // Contacts for different application -> Denied.
        contacts.value = MessagingContactsUiState(
            owner = key,
            applicationId = otherAppId,
            status = ContactsStatus.Available(listOf(brokerContact)),
        )
        assertFalse(vm.select(key, appId, BROKER, confirmedStartState(), contacts, consume))
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        // Contacts for different owner generation -> Denied.
        contacts.value = MessagingContactsUiState(
            owner = renewedKey,
            applicationId = appId,
            status = ContactsStatus.Available(listOf(brokerContact)),
        )
        assertFalse(vm.select(key, appId, BROKER, confirmedStartState(), contacts, consume))
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        // Non-Available status -> Denied.
        contacts.value = MessagingContactsUiState(owner = key, applicationId = appId, status = ContactsStatus.Empty)
        assertFalse(vm.select(key, appId, BROKER, confirmedStartState(), contacts, consume))
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        assertEquals(0, consumeCalls)
        assertTrue(metadataCalls.isEmpty())
    }

    @Test
    fun generationSwitchAndSignOutClearLoadingAndAuthorizedAndIgnoreLateCallbacks() = runTest(dispatcher) {
        assertTrue(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 1L), contacts) { _, _, _, _ ->
                conversationId
            },
        )
        runCurrent()
        assertEquals(1, metadataCalls.size)

        // Generation switch mid-flight clears to Idle and ignores late success.
        sessions.value = borrowerSession.copy(key = renewedKey)
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Idle, vm.state.value)

        metadataCalls.single().reply.resume(Result.success(validMetadata()))
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Idle, vm.state.value)

        // Authorize under renewedKey, then sign out -> clears selection with no old result.
        contacts.value = MessagingContactsUiState(
            owner = renewedKey,
            applicationId = appId,
            status = ContactsStatus.Available(listOf(brokerContact)),
        )
        assertTrue(
            vm.select(renewedKey, appId, BROKER, confirmedStartState(sessionKey = renewedKey, routeId = 1L), contacts) { _, _, _, _ ->
                conversationId
            },
        )
        runCurrent()
        metadataCalls[1].reply.resume(Result.success(validMetadata()))
        runCurrent()
        assertTrue(vm.state.value is BorrowerConversationSelectionState.Authorized)

        sessions.value = SessionState.SignedOut
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Idle, vm.state.value)
    }

    @Test
    fun policyChangeAndAppSwitchInvalidateInFlightAndAuthorizedSelections() = runTest(dispatcher) {
        // 1. Policy change during Loading (BROKER removed from same app) -> Denied, late callback ignored.
        assertTrue(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 1L), contacts) { _, _, _, _ ->
                conversationId
            },
        )
        runCurrent()
        contacts.value = MessagingContactsUiState(
            owner = key,
            applicationId = appId,
            status = ContactsStatus.Available(listOf(underwriterContact)),
        )
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        metadataCalls.single().reply.resume(Result.success(validMetadata()))
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        // 2. Policy change after Authorized -> Denied.
        contacts.value = MessagingContactsUiState(
            owner = key,
            applicationId = appId,
            status = ContactsStatus.Available(listOf(brokerContact)),
        )
        assertTrue(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 2L), contacts) { _, _, _, _ ->
                conversationId
            },
        )
        runCurrent()
        metadataCalls[1].reply.resume(Result.success(validMetadata()))
        runCurrent()
        assertTrue(vm.state.value is BorrowerConversationSelectionState.Authorized)

        contacts.value = MessagingContactsUiState(
            owner = key,
            applicationId = appId,
            status = ContactsStatus.Unavailable,
        )
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)

        // 3. App switch after Authorized via fresh getter + recheckContacts -> Idle.
        var latestContacts = MessagingContactsUiState(
            owner = key,
            applicationId = appId,
            status = ContactsStatus.Available(listOf(brokerContact)),
        )
        assertTrue(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 3L), freshContacts = { latestContacts }) { _, _, _, _ ->
                conversationId
            },
        )
        runCurrent()
        metadataCalls[2].reply.resume(Result.success(validMetadata()))
        runCurrent()
        assertTrue(vm.state.value is BorrowerConversationSelectionState.Authorized)

        latestContacts = MessagingContactsUiState(
            owner = key,
            applicationId = otherAppId,
            status = ContactsStatus.Available(listOf(brokerContact)),
        )
        vm.recheckContacts(latestContacts)
        assertEquals(BorrowerConversationSelectionState.Idle, vm.state.value)
    }

    @Test
    fun freshContactsGetterRechecksBeforePublishingAuthorized() = runTest(dispatcher) {
        var latestContacts = MessagingContactsUiState(
            owner = key,
            applicationId = appId,
            status = ContactsStatus.Available(listOf(brokerContact)),
        )
        assertTrue(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 1L), freshContacts = { latestContacts }) { _, _, _, _ ->
                conversationId
            },
        )
        runCurrent()
        assertEquals(1, metadataCalls.size)

        // Policy changes while metadata GET is in-flight.
        latestContacts = MessagingContactsUiState(
            owner = key,
            applicationId = appId,
            status = ContactsStatus.Available(listOf(underwriterContact)),
        )
        metadataCalls.single().reply.resume(Result.success(validMetadata()))
        runCurrent()

        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)
    }

    @Test
    fun metadataAttributeMismatchesProduceMetadataMismatchAndCannotRetry() = runTest(dispatcher) {
        val mismatchedCases = listOf(
            validMetadata(id = "different_conv"),
            validMetadata(applicationId = otherAppId),
            validMetadata(type = UNDERWRITER.name),
            validMetadata(type = "broker"),
            validMetadata(participants = listOf(brokerContact.uid)),
        )

        mismatchedCases.forEachIndexed { index, badMetadata ->
            val routeId = (index + 1).toLong()
            assertTrue(
                vm.select(key, appId, BROKER, confirmedStartState(routeId = routeId), contacts) { _, _, _, _ ->
                    conversationId
                },
            )
            runCurrent()
            metadataCalls[index].reply.resume(Result.success(badMetadata))
            runCurrent()
            assertEquals(BorrowerConversationSelectionState.MetadataMismatch, vm.state.value)
            assertFalse(vm.retry(contacts))
        }
        assertEquals(mismatchedCases.size, metadataCalls.size)
    }

    @Test
    fun unconfirmedDoesNotAutoRetryAndAllowsValidExplicitRetryOnly() = runTest(dispatcher) {
        var consumeCalls = 0
        assertTrue(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 1L), contacts) { _, _, _, _ ->
                consumeCalls++
                conversationId
            },
        )
        runCurrent()
        assertEquals(1, metadataCalls.size)

        // Transient IO error -> Unconfirmed, nothing auto-retries.
        metadataCalls[0].reply.resume(Result.failure(IOException("timeout")))
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Unconfirmed, vm.state.value)
        assertEquals(1, metadataCalls.size)
        assertEquals(1, consumeCalls)

        // Explicit retry while valid -> single GET without re-consuming start route.
        assertTrue(vm.retry(contacts))
        assertEquals(BorrowerConversationSelectionState.Loading, vm.state.value)
        runCurrent()
        assertEquals(2, metadataCalls.size)
        assertEquals(1, consumeCalls)

        // 503 -> Unconfirmed again.
        metadataCalls[1].reply.resume(Result.failure(httpError(503)))
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Unconfirmed, vm.state.value)

        // Second explicit retry succeeds -> Authorized.
        assertTrue(vm.retry(contacts))
        runCurrent()
        assertEquals(3, metadataCalls.size)
        metadataCalls[2].reply.resume(Result.success(validMetadata()))
        runCurrent()
        assertTrue(vm.state.value is BorrowerConversationSelectionState.Authorized)

        // Retry is rejected once Authorized.
        assertFalse(vm.retry(contacts))
        assertEquals(3, metadataCalls.size)
    }

    @Test
    fun deniedHttpAndStaleSessionOutcomesCannotRetryAndCloseClearsSelection() = runTest(dispatcher) {
        // 403 -> Denied, retry blocked.
        assertTrue(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 1L), contacts) { _, _, _, _ ->
                conversationId
            },
        )
        runCurrent()
        metadataCalls[0].reply.resume(Result.failure(httpError(403)))
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Denied, vm.state.value)
        assertFalse(vm.retry(contacts))

        // StaleSession -> clears to Idle, retry blocked.
        assertTrue(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 2L), contacts) { _, _, _, _ ->
                conversationId
            },
        )
        runCurrent()
        metadataCalls[1].reply.resume(Result.failure(PrivateTokenException.StaleSession(key, renewedKey)))
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Idle, vm.state.value)
        assertFalse(vm.retry(contacts))

        // Scoped close ignores mismatched target, clears exact target, and ignores late callback.
        assertTrue(
            vm.select(key, appId, BROKER, confirmedStartState(routeId = 3L), contacts) { _, _, _, _ ->
                conversationId
            },
        )
        runCurrent()
        vm.close(key, otherAppId, BROKER)
        vm.close(key, appId, UNDERWRITER)
        assertEquals(BorrowerConversationSelectionState.Loading, vm.state.value)

        vm.close(key, appId, BROKER)
        assertEquals(BorrowerConversationSelectionState.Idle, vm.state.value)

        metadataCalls[2].reply.resume(Result.success(validMetadata()))
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Idle, vm.state.value)
        assertEquals(3, metadataCalls.size)
    }
}
