package com.mortgee.al_mobile.ui.messaging

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ConversationMetadataDto
import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.repository.ConversationReadRepository
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.data.session.SessionOwner
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import retrofit2.HttpException

/**
 * Immutable, redacted conversation handle exposed to the conversation shell only after
 * borrower session, current contacts authorization, one-shot route consumption, and
 * metadata verification all succeed for the exact same scope.
 */
data class AuthorizedConversationSelection(
    val key: SessionKey,
    val applicationId: String,
    val conversationType: ConversationType,
    val conversationId: String,
) {
    override fun toString(): String = "AuthorizedConversationSelection(redacted)"
}

sealed interface BorrowerConversationSelectionState {
    data object Idle : BorrowerConversationSelectionState
    data object Loading : BorrowerConversationSelectionState
    data object Denied : BorrowerConversationSelectionState
    data object MetadataMismatch : BorrowerConversationSelectionState
    data object Unconfirmed : BorrowerConversationSelectionState
    data class Authorized(
        val selection: AuthorizedConversationSelection,
    ) : BorrowerConversationSelectionState {
        override fun toString(): String = "Authorized(redacted)"
    }
}

/**
 * Small Hilt state holder that gates borrower conversation selection before opening the
 * conversation shell. Does not construct or own any other ViewModel.
 */
@HiltViewModel
class BorrowerConversationSelectionViewModel internal constructor(
    private val sessions: StateFlow<SessionState>,
    private val getMetadata: suspend (SessionKey, String) -> Result<ConversationMetadataDto>,
) : ViewModel() {

    @Inject
    constructor(
        sessionOwner: SessionOwner,
        readRepository: ConversationReadRepository,
    ) : this(sessionOwner.sessionState, readRepository::getConversation)

    private data class SelectionTarget(
        val key: SessionKey,
        val applicationId: String,
        val conversationType: ConversationType,
        val conversationId: String,
    ) {
        override fun toString(): String = "SelectionTarget(redacted)"
    }

    private data class ConsumedRoute(
        val applicationId: String,
        val conversationType: ConversationType,
        val routeId: Long,
    ) {
        override fun toString(): String = "ConsumedRoute(redacted)"
    }

    private val _state = MutableStateFlow<BorrowerConversationSelectionState>(
        BorrowerConversationSelectionState.Idle,
    )
    val state: StateFlow<BorrowerConversationSelectionState> = _state.asStateFlow()

    private val consumedRoutes = mutableSetOf<ConsumedRoute>()
    private var sessionScopeKey: SessionKey? = sessions.value.activeBorrowerKey()
    private var activeTarget: SelectionTarget? = null
    private var pendingUnconfirmed: SelectionTarget? = null
    private var requestJob: Job? = null
    private var contactsObserverJob: Job? = null
    private var nextToken: Long = 0L
    private var activeToken: Long = 0L
    private var isReserving: Boolean = false

    init {
        viewModelScope.launch {
            sessions.collect { latest ->
                handleSessionUpdate(latest)
            }
        }
    }

    /**
     * Authorizes a confirmed route using an existing [ConversationStartViewModel] strictly for
     * synchronous state inspection and one-shot [ConversationStartViewModel.consumeRoute].
     * No reference to [startViewModel] is retained.
     */
    @MainThread
    fun select(
        expectedKey: SessionKey,
        expectedAppId: String,
        expectedType: ConversationType,
        startViewModel: ConversationStartViewModel,
        contactsState: StateFlow<MessagingContactsUiState>,
    ): Boolean = select(
        expectedKey = expectedKey,
        expectedAppId = expectedAppId,
        expectedType = expectedType,
        startState = startViewModel.state.value,
        contactsState = contactsState,
        consumeRoute = startViewModel::consumeRoute,
    )

    /**
     * Authorizes a confirmed route using an existing [ConversationStartViewModel] and a fresh
     * contacts state getter. No reference to [startViewModel] is retained.
     */
    @MainThread
    fun select(
        expectedKey: SessionKey,
        expectedAppId: String,
        expectedType: ConversationType,
        startViewModel: ConversationStartViewModel,
        freshContacts: () -> MessagingContactsUiState,
    ): Boolean = select(
        expectedKey = expectedKey,
        expectedAppId = expectedAppId,
        expectedType = expectedType,
        startState = startViewModel.state.value,
        freshContacts = freshContacts,
        consumeRoute = startViewModel::consumeRoute,
    )

    /**
     * Decoupled seam accepting typed [ConversationStartUiState], a live contacts [StateFlow],
     * and an explicit one-shot [consumeRoute] callback.
     */
    @MainThread
    fun select(
        expectedKey: SessionKey,
        expectedAppId: String,
        expectedType: ConversationType,
        startState: ConversationStartUiState,
        contactsState: StateFlow<MessagingContactsUiState>,
        consumeRoute: (SessionKey, String, ConversationType, Long) -> String?,
    ): Boolean = selectInternal(
        expectedKey = expectedKey,
        expectedAppId = expectedAppId,
        expectedType = expectedType,
        startState = startState,
        contactsFlow = contactsState,
        freshContacts = contactsState::value,
        consumeRoute = consumeRoute,
    )

    /**
     * Decoupled seam accepting typed [ConversationStartUiState], a fresh contacts getter,
     * and an explicit one-shot [consumeRoute] callback.
     */
    @MainThread
    fun select(
        expectedKey: SessionKey,
        expectedAppId: String,
        expectedType: ConversationType,
        startState: ConversationStartUiState,
        freshContacts: () -> MessagingContactsUiState,
        consumeRoute: (SessionKey, String, ConversationType, Long) -> String?,
    ): Boolean = selectInternal(
        expectedKey = expectedKey,
        expectedAppId = expectedAppId,
        expectedType = expectedType,
        startState = startState,
        contactsFlow = null,
        freshContacts = freshContacts,
        consumeRoute = consumeRoute,
    )

    /**
     * Explicitly retries metadata verification once for an [BorrowerConversationSelectionState.Unconfirmed]
     * selection without automatically restarting or re-consuming the start route.
     */
    @MainThread
    fun retry(contactsState: StateFlow<MessagingContactsUiState>): Boolean =
        retryInternal(contactsFlow = contactsState, freshContacts = contactsState::value)

    /**
     * Explicitly retries metadata verification once for an [BorrowerConversationSelectionState.Unconfirmed]
     * selection using a fresh contacts getter.
     */
    @MainThread
    fun retry(freshContacts: () -> MessagingContactsUiState): Boolean =
        retryInternal(contactsFlow = null, freshContacts = freshContacts)

    /**
     * Rechecks the current selection against an updated [MessagingContactsUiState] for callers
     * that supply a fresh contacts getter instead of a [StateFlow].
     */
    @MainThread
    fun recheckContacts(contactsState: MessagingContactsUiState) {
        syncSessionScope()
        handleContactsUpdate(contactsState)
    }

    /** Clears the current selection and cancels any in-flight verification. */
    @MainThread
    fun close() {
        clearSelection()
    }

    /**
     * Clears the current selection only if it matches [key] and [applicationId] (and
     * [conversationType] when provided), preventing stale close callbacks from clearing a newer
     * selection.
     */
    @MainThread
    fun close(
        key: SessionKey,
        applicationId: String,
        conversationType: ConversationType? = null,
    ) {
        val current = activeTarget ?: pendingUnconfirmed ?: return
        if (current.key != key || current.applicationId != applicationId) return
        if (conversationType != null && current.conversationType != conversationType) return
        clearSelection()
    }

    private fun selectInternal(
        expectedKey: SessionKey,
        expectedAppId: String,
        expectedType: ConversationType,
        startState: ConversationStartUiState,
        contactsFlow: StateFlow<MessagingContactsUiState>?,
        freshContacts: () -> MessagingContactsUiState,
        consumeRoute: (SessionKey, String, ConversationType, Long) -> String?,
    ): Boolean {
        syncSessionScope()
        if (isReserving || requestJob != null) return false

        val confirmed = startState.status as? StartStatus.Confirmed
        val routeKey = confirmed?.let { ConsumedRoute(expectedAppId, expectedType, it.routeId) }

        if (_state.value is BorrowerConversationSelectionState.Authorized &&
            routeKey != null &&
            routeKey in consumedRoutes
        ) {
            return false
        }

        if (!isCurrentBorrower(expectedKey) ||
            expectedAppId.isBlank() ||
            confirmed == null ||
            routeKey == null ||
            routeKey in consumedRoutes ||
            startState.key != expectedKey ||
            startState.appId != expectedAppId ||
            startState.chosenType != expectedType ||
            !isContactsAuthorized(freshContacts(), expectedKey, expectedAppId, expectedType)
        ) {
            denyWithoutLaunch()
            return false
        }

        // Reserve before one-shot route consumption and coroutine launch.
        cancelActiveWork()
        val token = activeToken
        isReserving = true
        val conversationId = try {
            consumeRoute(expectedKey, expectedAppId, expectedType, confirmed.routeId)
        } catch (_: Exception) {
            null
        } finally {
            isReserving = false
        }

        if (activeToken != token) {
            return false
        }

        if (conversationId == null) {
            denyWithoutLaunch()
            return false
        }
        consumedRoutes.add(routeKey)

        if (!CONVERSATION_ID_PATTERN.matches(conversationId)) {
            denyWithoutLaunch()
            return false
        }

        // Re-verify session and fresh contacts in case consumeRoute triggered a synchronous change.
        if (!isCurrentBorrower(expectedKey)) {
            clearSelection()
            return false
        }
        val postConsumeContacts = freshContacts()
        if (!isContactsAuthorized(postConsumeContacts, expectedKey, expectedAppId, expectedType)) {
            denyWithoutLaunch()
            return false
        }

        val target = SelectionTarget(
            key = expectedKey,
            applicationId = expectedAppId,
            conversationType = expectedType,
            conversationId = conversationId,
        )
        launchMetadataVerification(
            target = target,
            token = token,
            contactsFlow = contactsFlow,
            freshContacts = freshContacts,
        )
        return true
    }

    private fun retryInternal(
        contactsFlow: StateFlow<MessagingContactsUiState>?,
        freshContacts: () -> MessagingContactsUiState,
    ): Boolean {
        syncSessionScope()
        if (isReserving || requestJob != null) return false
        if (_state.value != BorrowerConversationSelectionState.Unconfirmed) return false
        val target = pendingUnconfirmed ?: return false

        if (!isCurrentBorrower(target.key)) {
            clearSelection()
            return false
        }
        val latestContacts = freshContacts()
        if (!isContactsAuthorized(latestContacts, target.key, target.applicationId, target.conversationType)) {
            invalidateForContacts(latestContacts, target)
            return false
        }

        val token = ++nextToken
        activeToken = token
        launchMetadataVerification(
            target = target,
            token = token,
            contactsFlow = contactsFlow,
            freshContacts = freshContacts,
        )
        return true
    }

    private fun launchMetadataVerification(
        target: SelectionTarget,
        token: Long,
        contactsFlow: StateFlow<MessagingContactsUiState>?,
        freshContacts: () -> MessagingContactsUiState,
    ) {
        contactsObserverJob?.cancel()
        contactsObserverJob = null
        activeTarget = target
        pendingUnconfirmed = null

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            if (activeToken != token || !isActive) return@launch
            if (!isCurrentBorrower(target.key)) {
                clearSelection()
                return@launch
            }
            val beforeContacts = freshContacts()
            if (!isContactsAuthorized(beforeContacts, target.key, target.applicationId, target.conversationType)) {
                invalidateForContacts(beforeContacts, target)
                return@launch
            }

            val result = try {
                getMetadata(target.key, target.conversationId)
            } catch (cancelled: CancellationException) {
                if (activeToken == token) {
                    requestJob = null
                    activeTarget = null
                    pendingUnconfirmed = target
                    _state.value = BorrowerConversationSelectionState.Unconfirmed
                }
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }

            if (activeToken != token || requestJob !== coroutineContext[Job] || !isActive) {
                return@launch
            }
            requestJob = null

            if (!isCurrentBorrower(target.key)) {
                clearSelection()
                return@launch
            }
            val afterContacts = freshContacts()
            if (!isContactsAuthorized(afterContacts, target.key, target.applicationId, target.conversationType)) {
                invalidateForContacts(afterContacts, target)
                return@launch
            }

            val error = result.exceptionOrNull()
            if (error == null) {
                val metadata = result.getOrThrow()
                if (matchesMetadata(metadata, target)) {
                    pendingUnconfirmed = null
                    _state.value = BorrowerConversationSelectionState.Authorized(
                        AuthorizedConversationSelection(
                            key = target.key,
                            applicationId = target.applicationId,
                            conversationType = target.conversationType,
                            conversationId = target.conversationId,
                        ),
                    )
                } else {
                    contactsObserverJob?.cancel()
                    contactsObserverJob = null
                    activeTarget = null
                    pendingUnconfirmed = null
                    _state.value = BorrowerConversationSelectionState.MetadataMismatch
                }
                return@launch
            }

            when (error) {
                is CancellationException -> {
                    activeTarget = null
                    pendingUnconfirmed = target
                    _state.value = BorrowerConversationSelectionState.Unconfirmed
                    throw error
                }
                is PrivateTokenException.NoActiveSession,
                is PrivateTokenException.StaleSession,
                -> clearSelection()
                is HttpException -> {
                    if (error.code() == 401 || error.code() == 403 || error.code() == 404) {
                        contactsObserverJob?.cancel()
                        contactsObserverJob = null
                        activeTarget = null
                        pendingUnconfirmed = null
                        _state.value = BorrowerConversationSelectionState.Denied
                    } else {
                        activeTarget = null
                        pendingUnconfirmed = target
                        _state.value = BorrowerConversationSelectionState.Unconfirmed
                    }
                }
                else -> {
                    activeTarget = null
                    pendingUnconfirmed = target
                    _state.value = BorrowerConversationSelectionState.Unconfirmed
                }
            }
        }

        requestJob = job
        _state.value = BorrowerConversationSelectionState.Loading

        if (contactsFlow != null) {
            contactsObserverJob = viewModelScope.launch {
                contactsFlow.collect { latest ->
                    handleContactsUpdate(latest)
                }
            }
        }

        job.start()
    }

    private fun syncSessionScope() {
        handleSessionUpdate(sessions.value)
    }

    private fun handleSessionUpdate(latest: SessionState) {
        val borrowerKey = latest.activeBorrowerKey()
        if (borrowerKey != sessionScopeKey) {
            sessionScopeKey = borrowerKey
            consumedRoutes.clear()
            clearSelection()
        }
    }

    private fun handleContactsUpdate(latest: MessagingContactsUiState) {
        val target = activeTarget ?: pendingUnconfirmed ?: return
        if (!isCurrentBorrower(target.key)) {
            clearSelection()
            return
        }
        if (!isContactsAuthorized(latest, target.key, target.applicationId, target.conversationType)) {
            invalidateForContacts(latest, target)
        }
    }

    private fun invalidateForContacts(
        latest: MessagingContactsUiState,
        target: SelectionTarget,
    ) {
        val sameApp = latest.owner == target.key && latest.applicationId == target.applicationId
        cancelActiveWork()
        _state.value = if (sameApp) {
            BorrowerConversationSelectionState.Denied
        } else {
            BorrowerConversationSelectionState.Idle
        }
    }

    private fun denyWithoutLaunch() {
        cancelActiveWork()
        _state.value = BorrowerConversationSelectionState.Denied
    }

    private fun clearSelection() {
        cancelActiveWork()
        _state.value = BorrowerConversationSelectionState.Idle
    }

    private fun cancelActiveWork() {
        activeToken = ++nextToken
        val oldRequest = requestJob
        val oldObserver = contactsObserverJob
        requestJob = null
        contactsObserverJob = null
        activeTarget = null
        pendingUnconfirmed = null
        oldObserver?.cancel()
        oldRequest?.cancel()
    }

    private fun isCurrentBorrower(expectedKey: SessionKey): Boolean {
        val current = sessions.value.activeBorrowerKey() ?: return false
        return current == expectedKey
    }

    private fun isContactsAuthorized(
        contactsState: MessagingContactsUiState,
        expectedKey: SessionKey,
        expectedAppId: String,
        expectedType: ConversationType,
    ): Boolean {
        if (contactsState.owner != expectedKey || contactsState.applicationId != expectedAppId) {
            return false
        }
        val available = contactsState.status as? ContactsStatus.Available ?: return false
        // Require exact ConversationType offered; never infer authority from role labels.
        return available.contacts.any { it.conversationType == expectedType.name }
    }

    private fun matchesMetadata(
        metadata: ConversationMetadataDto,
        target: SelectionTarget,
    ): Boolean =
        metadata.conversationId == target.conversationId &&
            metadata.applicationId == target.applicationId &&
            metadata.conversationType == target.conversationType.name &&
            target.key.uid in metadata.participantIds

    private fun SessionState.activeBorrowerKey(): SessionKey? {
        val authenticated = this as? SessionState.Authenticated ?: return null
        if (authenticated.role != BackendRole.BORROWER) return null
        if (authenticated.key.uid.isBlank() || authenticated.uid != authenticated.key.uid) return null
        return authenticated.key
    }

    private companion object {
        val CONVERSATION_ID_PATTERN = Regex("[A-Za-z0-9_-]+")
    }
}
