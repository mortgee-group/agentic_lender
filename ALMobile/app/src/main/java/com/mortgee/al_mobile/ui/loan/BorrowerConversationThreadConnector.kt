package com.mortgee.al_mobile.ui.loan

import androidx.activity.compose.BackHandler
import androidx.annotation.MainThread
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.messaging.AuthorizedConversationSelection
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionState
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionViewModel
import com.mortgee.al_mobile.ui.messaging.ContactsStatus
import com.mortgee.al_mobile.ui.messaging.ConversationHistoryUiState
import com.mortgee.al_mobile.ui.messaging.ConversationHistoryViewModel
import com.mortgee.al_mobile.ui.messaging.ConversationSendUiState
import com.mortgee.al_mobile.ui.messaging.ConversationSendViewModel
import com.mortgee.al_mobile.ui.messaging.HistoryOwner
import com.mortgee.al_mobile.ui.messaging.MessagingContactsUiState
import com.mortgee.al_mobile.ui.messaging.MessagingContactsViewModel
import com.mortgee.al_mobile.ui.messaging.SendOwner
import com.mortgee.al_mobile.ui.messaging.SendStatus
import com.mortgee.al_mobile.ui.messaging.conversation.ConversationMessageComposerStatus
import com.mortgee.al_mobile.ui.messaging.conversation.ConversationThreadHistory
import com.mortgee.al_mobile.ui.messaging.conversation.ConversationThreadMessage
import com.mortgee.al_mobile.ui.messaging.conversation.ConversationThreadPane
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Process-local, in-memory handle for an authorized borrower conversation thread.
 * Never placed in SavedState or persisted across process death.
 */
internal data class ActiveBorrowerThread(
    val selectionToken: Any,
    val key: SessionKey,
    val applicationId: String,
    val conversationType: ConversationType,
    val conversationId: String,
    val openGeneration: Long,
) {
    val historyOwner: HistoryOwner
        get() = HistoryOwner(key = key, conversationId = conversationId)

    val sendOwner: SendOwner
        get() = SendOwner(key = key, conversationId = conversationId)

    internal fun matchesExact(other: ActiveBorrowerThread): Boolean =
        openGeneration == other.openGeneration &&
            selectionToken === other.selectionToken &&
            key == other.key &&
            applicationId == other.applicationId &&
            conversationType == other.conversationType &&
            conversationId == other.conversationId

    override fun toString(): String = "ActiveBorrowerThread(redacted)"
}

internal data class DiscardDraftPrompt(
    val thread: ActiveBorrowerThread,
    val promptGeneration: Long,
) {
    internal fun matchesExact(other: DiscardDraftPrompt): Boolean =
        promptGeneration == other.promptGeneration &&
            thread.matchesExact(other.thread)

    override fun toString(): String = "DiscardDraftPrompt(redacted)"
}

private fun MessagingContactsUiState.hasVerifiedContact(
    owner: SessionKey,
    applicationId: String,
    conversationType: ConversationType,
): Boolean {
    if (this.owner != owner || this.applicationId != applicationId) return false
    val available = status as? ContactsStatus.Available ?: return false
    return available.contacts.any { contact ->
        when (conversationType) {
            ConversationType.BROKER ->
                contact.role == "broker" && contact.conversationType == ConversationType.BROKER.name
            ConversationType.UNDERWRITER ->
                contact.role == "underwriter" && contact.conversationType == ConversationType.UNDERWRITER.name
        }
    }
}

internal fun isBorrowerThreadScopeValid(
    expectedKey: SessionKey,
    expectedAppId: String,
    expectedType: ConversationType,
    expectedConversationId: String,
    expectedSelectionToken: Any,
    authenticatedState: SessionState.Authenticated,
    sessionOwner: SessionOwner?,
    contactsGate: ContactsSelectionGate,
    statusOpenOwner: SessionKey?,
    statusState: ApplicationStatusUiState,
    contactsState: MessagingContactsUiState,
    selectionState: BorrowerConversationSelectionState,
): Boolean {
    if (sessionOwner == null) return false
    if (expectedAppId.isBlank() || expectedConversationId.isBlank()) return false

    val liveKey = sessionOwner.sessionState.value.activeBorrowerKey() ?: return false
    if (liveKey != expectedKey) return false
    if (authenticatedState.role != BackendRole.BORROWER ||
        authenticatedState.key != expectedKey ||
        authenticatedState.uid != expectedKey.uid
    ) {
        return false
    }

    val activeSelection = contactsGate.activeFor(
        owner = liveKey,
        isBorrower = true,
        statusOpenOwner = statusOpenOwner,
    ) ?: return false
    if (activeSelection.token !== expectedSelectionToken ||
        activeSelection.owner != expectedKey ||
        activeSelection.applicationId != expectedAppId
    ) {
        return false
    }

    val loadedStatuses = statusState as? ApplicationStatusUiState.Loaded ?: return false
    if (loadedStatuses.owner != expectedKey ||
        loadedStatuses.rows.none { it.applicationId == expectedAppId }
    ) {
        return false
    }

    if (!contactsState.hasVerifiedContact(expectedKey, expectedAppId, expectedType)) {
        return false
    }

    val authorized = (selectionState as? BorrowerConversationSelectionState.Authorized)
        ?.selection ?: return false
    return authorized.key == expectedKey &&
        authorized.applicationId == expectedAppId &&
        authorized.conversationType == expectedType &&
        authorized.conversationId == expectedConversationId
}

internal fun mapHistoryToThreadHistory(
    expected: ActiveBorrowerThread,
    state: ConversationHistoryUiState,
    hasPendingConfirmedReceipt: Boolean = false,
): ConversationThreadHistory {
    if (hasPendingConfirmedReceipt) {
        return ConversationThreadHistory.Loading
    }
    return when (state) {
        ConversationHistoryUiState.Initial,
        is ConversationHistoryUiState.Loading,
        -> ConversationThreadHistory.Loading

        is ConversationHistoryUiState.Failed -> ConversationThreadHistory.Unavailable
        is ConversationHistoryUiState.Empty -> ConversationThreadHistory.Empty
        is ConversationHistoryUiState.Loaded -> {
            if (state.owner != expected.historyOwner || state.page.conversationId != expected.conversationId) {
                ConversationThreadHistory.Unavailable
            } else {
                ConversationThreadHistory.Loaded(
                    messages = state.page.messages.map { dto ->
                        ConversationThreadMessage(
                            conversationId = dto.conversationId,
                            messageId = dto.messageId,
                            senderId = dto.senderId,
                            body = dto.message,
                            createdAt = dto.createdAt,
                        )
                    },
                )
            }
        }
    }
}

internal fun mapSendStatusToComposerStatus(status: SendStatus): ConversationMessageComposerStatus =
    when (status) {
        SendStatus.Sending -> ConversationMessageComposerStatus.Sending
        SendStatus.Unconfirmed -> ConversationMessageComposerStatus.Unconfirmed
        is SendStatus.Denied -> ConversationMessageComposerStatus.Unavailable
        SendStatus.Idle,
        SendStatus.InvalidDraft,
        SendStatus.TokenUnavailable,
        is SendStatus.Rejected,
        is SendStatus.Confirmed,
        -> ConversationMessageComposerStatus.Ready
    }

/**
 * Retained in-memory lifecycle owner for the active borrower conversation thread.
 *
 * Scoped to the current ViewModelStore so same-owner configuration recreation preserves
 * the active thread, history/send state, and discard prompt without writing identifiers
 * or drafts into SavedState. Observes the authoritative [SessionOwner.sessionState] in
 * [viewModelScope] so real owner loss, role loss, or account/generation switches override
 * prompts and invoke `open(null, null)` on attached history/send ViewModels even when UI
 * is unmounted.
 */
@HiltViewModel
class BorrowerConversationThreadLifecycleViewModel internal constructor(
    private val sessions: StateFlow<SessionState>,
) : ViewModel() {

    @Inject
    constructor(sessionOwner: SessionOwner) : this(sessionOwner.sessionState)

    internal var activeThread by mutableStateOf<ActiveBorrowerThread?>(null)
        private set

    internal var activeDiscardDraftPrompt by mutableStateOf<DiscardDraftPrompt?>(null)
        private set

    internal val showDiscardDraftDialog: Boolean
        get() = activeDiscardDraftPrompt != null

    private var observedBorrowerKey: SessionKey? = sessions.value.activeBorrowerKey()
    private var nextOpenGeneration: Long = 0L
    private var nextPromptGeneration: Long = 0L
    private var begunOpenGeneration: Long = 0L

    private var attachedHistory: ConversationHistoryViewModel? = null
    private var attachedSend: ConversationSendViewModel? = null
    private var attachedSelection: BorrowerConversationSelectionViewModel? = null
    private var attachedContactsLifecycle: BorrowerContactsLifecycleViewModel? = null

    init {
        viewModelScope.launch {
            sessions.collect { latest ->
                handleSessionState(latest)
            }
        }
    }

    internal fun activeThreadFor(selection: ContactsSelection): ActiveBorrowerThread? {
        val current = activeThread ?: return null
        val liveKey = sessions.value.activeBorrowerKey() ?: return null
        return current.takeIf {
            it.selectionToken === selection.token &&
                it.key == selection.owner &&
                it.key == liveKey &&
                it.applicationId == selection.applicationId
        }
    }

    @MainThread
    internal fun openThread(
        selection: ContactsSelection,
        authorized: AuthorizedConversationSelection,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner?,
        contactsGate: ContactsSelectionGate,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        selectionViewModel: BorrowerConversationSelectionViewModel,
        contactsLifecycleViewModel: BorrowerContactsLifecycleViewModel,
    ): Boolean {
        attach(
            historyViewModel = null,
            sendViewModel = null,
            selectionViewModel = selectionViewModel,
            contactsLifecycleViewModel = contactsLifecycleViewModel,
        )
        handleSessionState(sessions.value)
        if (sessions.value.activeBorrowerKey() != authorized.key) return false

        val valid = isBorrowerThreadScopeValid(
            expectedKey = authorized.key,
            expectedAppId = authorized.applicationId,
            expectedType = authorized.conversationType,
            expectedConversationId = authorized.conversationId,
            expectedSelectionToken = selection.token,
            authenticatedState = authenticatedState,
            sessionOwner = sessionOwner,
            contactsGate = contactsGate,
            statusOpenOwner = statusOpenOwner,
            statusState = statusState,
            contactsState = contactsState,
            selectionState = selectionViewModel.state.value,
        )
        if (!valid) return false

        val existing = activeThread
        if (existing != null &&
            existing.selectionToken === selection.token &&
            existing.key == authorized.key &&
            existing.applicationId == authorized.applicationId &&
            existing.conversationType == authorized.conversationType &&
            existing.conversationId == authorized.conversationId
        ) {
            return true
        }

        val opened = ActiveBorrowerThread(
            selectionToken = selection.token,
            key = authorized.key,
            applicationId = authorized.applicationId,
            conversationType = authorized.conversationType,
            conversationId = authorized.conversationId,
            openGeneration = ++nextOpenGeneration,
        )
        activeDiscardDraftPrompt = null
        activeThread = opened
        return true
    }

    /**
     * Begins history and send ViewModels once per [ActiveBorrowerThread.openGeneration].
     * Re-invocation for the same generation (e.g., configuration recreation) is a no-op.
     */
    @MainThread
    internal fun beginActiveThread(
        thread: ActiveBorrowerThread,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner?,
        contactsGate: ContactsSelectionGate,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        selectionViewModel: BorrowerConversationSelectionViewModel,
        contactsLifecycleViewModel: BorrowerContactsLifecycleViewModel,
        historyViewModel: ConversationHistoryViewModel,
        sendViewModel: ConversationSendViewModel,
    ): Boolean {
        attach(
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
            selectionViewModel = selectionViewModel,
            contactsLifecycleViewModel = contactsLifecycleViewModel,
        )
        handleSessionState(sessions.value)
        val currentThread = activeThread
        if (currentThread == null || !currentThread.matchesExact(thread)) return false
        if (sessions.value.activeBorrowerKey() != thread.key) {
            clearForOwnerLoss()
            return false
        }
        val valid = isBorrowerThreadScopeValid(
            expectedKey = thread.key,
            expectedAppId = thread.applicationId,
            expectedType = thread.conversationType,
            expectedConversationId = thread.conversationId,
            expectedSelectionToken = thread.selectionToken,
            authenticatedState = authenticatedState,
            sessionOwner = sessionOwner,
            contactsGate = contactsGate,
            statusOpenOwner = statusOpenOwner,
            statusState = statusState,
            contactsState = contactsState,
            selectionState = selectionViewModel.state.value,
        )
        if (!valid) return false
        if (begunOpenGeneration == thread.openGeneration) return false

        begunOpenGeneration = thread.openGeneration
        historyViewModel.open(thread.key, thread.conversationId)
        sendViewModel.open(thread.key, thread.conversationId)
        return true
    }

    @MainThread
    internal fun syncHostScope(
        currentOwner: SessionKey,
        isBorrower: Boolean,
        isLoanFormOpen: Boolean,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsGate: ContactsSelectionGate,
        selectionViewModel: BorrowerConversationSelectionViewModel?,
    ) {
        attach(
            historyViewModel = null,
            sendViewModel = null,
            selectionViewModel = selectionViewModel,
            contactsLifecycleViewModel = null,
        )
        handleSessionState(sessions.value)

        val thread = activeThread ?: return
        val liveKey = sessions.value.activeBorrowerKey()
        if (liveKey == null || liveKey != thread.key || !isBorrower || currentOwner != thread.key) {
            clearForOwnerLoss()
            return
        }

        val activeSelection = contactsGate.activeFor(
            owner = liveKey,
            isBorrower = true,
            statusOpenOwner = statusOpenOwner,
        )
        val rowRemoved = statusState is ApplicationStatusUiState.Loaded &&
            statusState.owner == thread.key &&
            statusState.rows.none { it.applicationId == thread.applicationId }
        val authorized = (selectionViewModel?.state?.value as? BorrowerConversationSelectionState.Authorized)
            ?.selection
        val b1Mismatch = authorized == null ||
            authorized.key != thread.key ||
            authorized.applicationId != thread.applicationId ||
            authorized.conversationType != thread.conversationType ||
            authorized.conversationId != thread.conversationId

        if (isLoanFormOpen ||
            statusOpenOwner != thread.key ||
            activeSelection == null ||
            activeSelection.token !== thread.selectionToken ||
            rowRemoved ||
            b1Mismatch
        ) {
            closeKeepingOwnerGuard(liveKey = liveKey, clearB1AndBridge = false)
        }
    }

    @MainThread
    internal fun syncLiveThread(
        thread: ActiveBorrowerThread,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner?,
        contactsGate: ContactsSelectionGate,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        selectionViewModel: BorrowerConversationSelectionViewModel,
        historyViewModel: ConversationHistoryViewModel,
        sendViewModel: ConversationSendViewModel,
    ) {
        attach(
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
            selectionViewModel = selectionViewModel,
            contactsLifecycleViewModel = null,
        )
        handleSessionState(sessions.value)

        val currentThread = activeThread
        if (currentThread == null || !currentThread.matchesExact(thread)) return
        val liveKey = sessions.value.activeBorrowerKey()
        val ownerLiveKey = sessionOwner?.sessionState?.value?.activeBorrowerKey()
        if (liveKey == null || ownerLiveKey == null || liveKey != thread.key || ownerLiveKey != thread.key) {
            clearForOwnerLoss()
            return
        }

        val authorized = (selectionViewModel.state.value as? BorrowerConversationSelectionState.Authorized)
            ?.selection
        val b1Invalid = authorized == null ||
            authorized.key != thread.key ||
            authorized.applicationId != thread.applicationId ||
            authorized.conversationType != thread.conversationType ||
            authorized.conversationId != thread.conversationId
        val activeSelection = contactsGate.activeFor(
            owner = liveKey,
            isBorrower = true,
            statusOpenOwner = statusOpenOwner,
        )
        if (b1Invalid || activeSelection == null || activeSelection.token !== thread.selectionToken) {
            closeKeepingOwnerGuard(liveKey = liveKey, clearB1AndBridge = false)
            return
        }

        val scopeValid = isBorrowerThreadScopeValid(
            expectedKey = thread.key,
            expectedAppId = thread.applicationId,
            expectedType = thread.conversationType,
            expectedConversationId = thread.conversationId,
            expectedSelectionToken = thread.selectionToken,
            authenticatedState = authenticatedState,
            sessionOwner = sessionOwner,
            contactsGate = contactsGate,
            statusOpenOwner = statusOpenOwner,
            statusState = statusState,
            contactsState = contactsState,
            selectionState = selectionViewModel.state.value,
        )
        if (!scopeValid) {
            activeDiscardDraftPrompt = null
            return
        }

        val sendState = sendViewModel.state.value
        val historyState = historyViewModel.state.value
        val ownsHistory = historyViewModel.owns(thread.historyOwner, historyState)
        val ownsSend = sendViewModel.owns(thread.sendOwner, sendState)
        if (!ownsHistory || !ownsSend) {
            activeDiscardDraftPrompt = null
            return
        }

        val currentPrompt = activeDiscardDraftPrompt
        if (currentPrompt != null &&
            (!currentPrompt.thread.matchesExact(thread) || !hasDirtyEditableDraft(sendState))
        ) {
            activeDiscardDraftPrompt = null
        }

        val capturedReceipt = sendViewModel.pendingConfirmedReceipt.value
        if (capturedReceipt != null &&
            capturedReceipt.owner == thread.sendOwner &&
            capturedReceipt.messageId.isNotBlank() &&
            historyState !is ConversationHistoryUiState.Loading
        ) {
            val liveThread = activeThread
            val liveSelection = contactsGate.activeFor(
                owner = liveKey,
                isBorrower = true,
                statusOpenOwner = statusOpenOwner,
            )
            if (liveThread != null &&
                liveThread.matchesExact(thread) &&
                liveSelection != null &&
                liveSelection.token === thread.selectionToken &&
                historyViewModel.owns(thread.historyOwner) &&
                sendViewModel.owns(thread.sendOwner) &&
                historyViewModel.state.value !is ConversationHistoryUiState.Loading &&
                sendViewModel.pendingConfirmedReceipt.value == capturedReceipt
            ) {
                historyViewModel.refresh()
                sendViewModel.acknowledgeConfirmedReceipt(capturedReceipt)
            }
        }
    }

    @MainThread
    internal fun refreshHistory(
        thread: ActiveBorrowerThread,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner?,
        contactsGate: ContactsSelectionGate,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        selectionViewModel: BorrowerConversationSelectionViewModel,
        historyViewModel: ConversationHistoryViewModel,
        sendViewModel: ConversationSendViewModel,
    ): Boolean {
        if (!canDispatchAction(
                thread = thread,
                authenticatedState = authenticatedState,
                sessionOwner = sessionOwner,
                contactsGate = contactsGate,
                statusOpenOwner = statusOpenOwner,
                statusState = statusState,
                contactsState = contactsState,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            )
        ) {
            return false
        }
        historyViewModel.refresh()
        return true
    }

    @MainThread
    internal fun updateDraft(
        thread: ActiveBorrowerThread,
        draft: String,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner?,
        contactsGate: ContactsSelectionGate,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        selectionViewModel: BorrowerConversationSelectionViewModel,
        historyViewModel: ConversationHistoryViewModel,
        sendViewModel: ConversationSendViewModel,
    ): Boolean {
        if (!canDispatchAction(
                thread = thread,
                authenticatedState = authenticatedState,
                sessionOwner = sessionOwner,
                contactsGate = contactsGate,
                statusOpenOwner = statusOpenOwner,
                statusState = statusState,
                contactsState = contactsState,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            )
        ) {
            return false
        }
        if (mapSendStatusToComposerStatus(sendViewModel.state.value.status) != ConversationMessageComposerStatus.Ready) {
            return false
        }
        sendViewModel.updateDraft(draft)
        return true
    }

    @MainThread
    internal fun send(
        thread: ActiveBorrowerThread,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner?,
        contactsGate: ContactsSelectionGate,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        selectionViewModel: BorrowerConversationSelectionViewModel,
        historyViewModel: ConversationHistoryViewModel,
        sendViewModel: ConversationSendViewModel,
    ): Boolean {
        if (!canDispatchAction(
                thread = thread,
                authenticatedState = authenticatedState,
                sessionOwner = sessionOwner,
                contactsGate = contactsGate,
                statusOpenOwner = statusOpenOwner,
                statusState = statusState,
                contactsState = contactsState,
                selectionViewModel = selectionViewModel,
                historyViewModel = historyViewModel,
                sendViewModel = sendViewModel,
            )
        ) {
            return false
        }
        if (mapSendStatusToComposerStatus(sendViewModel.state.value.status) != ConversationMessageComposerStatus.Ready) {
            return false
        }
        if (sendViewModel.pendingConfirmedReceipt.value?.owner == thread.sendOwner) {
            return false
        }
        sendViewModel.send()
        return true
    }

    @MainThread
    internal fun requestBack(
        thread: ActiveBorrowerThread,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner?,
        contactsGate: ContactsSelectionGate,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        selectionViewModel: BorrowerConversationSelectionViewModel,
        contactsLifecycleViewModel: BorrowerContactsLifecycleViewModel,
        historyViewModel: ConversationHistoryViewModel,
        sendViewModel: ConversationSendViewModel,
    ): Boolean {
        handleSessionState(sessions.value)
        val currentThread = activeThread
        if (currentThread == null || !currentThread.matchesExact(thread)) return false

        attach(
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
            selectionViewModel = selectionViewModel,
            contactsLifecycleViewModel = contactsLifecycleViewModel,
        )

        val liveKey = sessions.value.activeBorrowerKey()
        val ownerLiveKey = sessionOwner?.sessionState?.value?.activeBorrowerKey()
        if (liveKey == null || ownerLiveKey == null || liveKey != thread.key || ownerLiveKey != thread.key) {
            clearForOwnerLoss()
            return false
        }

        val scopeValid = isBorrowerThreadScopeValid(
            expectedKey = thread.key,
            expectedAppId = thread.applicationId,
            expectedType = thread.conversationType,
            expectedConversationId = thread.conversationId,
            expectedSelectionToken = thread.selectionToken,
            authenticatedState = authenticatedState,
            sessionOwner = sessionOwner,
            contactsGate = contactsGate,
            statusOpenOwner = statusOpenOwner,
            statusState = statusState,
            contactsState = contactsState,
            selectionState = selectionViewModel.state.value,
        )
        if (!scopeValid) return false

        val sendState = sendViewModel.state.value
        if (!historyViewModel.owns(thread.historyOwner) || !sendViewModel.owns(thread.sendOwner, sendState)) {
            return false
        }

        if (sendState.status == SendStatus.Sending) {
            return false
        }

        if (hasDirtyEditableDraft(sendState)) {
            val existingPrompt = activeDiscardDraftPrompt
            if (existingPrompt == null || !existingPrompt.thread.matchesExact(thread)) {
                activeDiscardDraftPrompt = DiscardDraftPrompt(
                    thread = thread,
                    promptGeneration = ++nextPromptGeneration,
                )
            }
            return true
        }

        closeKeepingOwnerGuard(liveKey = liveKey, clearB1AndBridge = true)
        return true
    }

    @MainThread
    internal fun keepEditingDraft(prompt: DiscardDraftPrompt): Boolean {
        handleSessionState(sessions.value)
        val currentThread = activeThread ?: return false
        val currentPrompt = activeDiscardDraftPrompt ?: return false
        if (!currentThread.matchesExact(prompt.thread) || !currentPrompt.matchesExact(prompt)) {
            return false
        }
        activeDiscardDraftPrompt = null
        return true
    }

    @MainThread
    internal fun confirmDiscardAndLeave(
        prompt: DiscardDraftPrompt,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner?,
        contactsGate: ContactsSelectionGate,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        selectionViewModel: BorrowerConversationSelectionViewModel,
        contactsLifecycleViewModel: BorrowerContactsLifecycleViewModel,
        historyViewModel: ConversationHistoryViewModel,
        sendViewModel: ConversationSendViewModel,
    ): Boolean {
        handleSessionState(sessions.value)
        val currentThread = activeThread
        val currentPrompt = activeDiscardDraftPrompt
        if (currentThread == null ||
            currentPrompt == null ||
            !currentThread.matchesExact(prompt.thread) ||
            !currentPrompt.matchesExact(prompt)
        ) {
            return false
        }

        val thread = prompt.thread
        attach(
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
            selectionViewModel = selectionViewModel,
            contactsLifecycleViewModel = contactsLifecycleViewModel,
        )

        val liveKey = sessions.value.activeBorrowerKey()
        val ownerLiveKey = sessionOwner?.sessionState?.value?.activeBorrowerKey()
        if (liveKey == null || ownerLiveKey == null || liveKey != thread.key || ownerLiveKey != thread.key) {
            clearForOwnerLoss()
            return false
        }

        val scopeValid = isBorrowerThreadScopeValid(
            expectedKey = thread.key,
            expectedAppId = thread.applicationId,
            expectedType = thread.conversationType,
            expectedConversationId = thread.conversationId,
            expectedSelectionToken = thread.selectionToken,
            authenticatedState = authenticatedState,
            sessionOwner = sessionOwner,
            contactsGate = contactsGate,
            statusOpenOwner = statusOpenOwner,
            statusState = statusState,
            contactsState = contactsState,
            selectionState = selectionViewModel.state.value,
        )
        if (!scopeValid) return false

        val sendState = sendViewModel.state.value
        if (!historyViewModel.owns(thread.historyOwner) || !sendViewModel.owns(thread.sendOwner, sendState)) {
            return false
        }
        if (sendState.status == SendStatus.Sending) {
            activeDiscardDraftPrompt = null
            return false
        }

        closeKeepingOwnerGuard(liveKey = liveKey, clearB1AndBridge = true)
        return true
    }

    override fun onCleared() {
        clearForOwnerLoss()
        attachedHistory = null
        attachedSend = null
        attachedSelection = null
        attachedContactsLifecycle = null
        super.onCleared()
    }

    private fun canDispatchAction(
        thread: ActiveBorrowerThread,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner?,
        contactsGate: ContactsSelectionGate,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        selectionViewModel: BorrowerConversationSelectionViewModel,
        historyViewModel: ConversationHistoryViewModel,
        sendViewModel: ConversationSendViewModel,
    ): Boolean {
        handleSessionState(sessions.value)
        val currentThread = activeThread
        if (currentThread == null || !currentThread.matchesExact(thread)) return false
        if (sessions.value.activeBorrowerKey() != thread.key) {
            clearForOwnerLoss()
            return false
        }
        val scopeValid = isBorrowerThreadScopeValid(
            expectedKey = thread.key,
            expectedAppId = thread.applicationId,
            expectedType = thread.conversationType,
            expectedConversationId = thread.conversationId,
            expectedSelectionToken = thread.selectionToken,
            authenticatedState = authenticatedState,
            sessionOwner = sessionOwner,
            contactsGate = contactsGate,
            statusOpenOwner = statusOpenOwner,
            statusState = statusState,
            contactsState = contactsState,
            selectionState = selectionViewModel.state.value,
        )
        if (!scopeValid) return false
        return historyViewModel.owns(thread.historyOwner) && sendViewModel.owns(thread.sendOwner)
    }

    private fun hasDirtyEditableDraft(sendState: ConversationSendUiState): Boolean =
        mapSendStatusToComposerStatus(sendState.status) == ConversationMessageComposerStatus.Ready &&
            sendState.draft.isNotEmpty()

    private fun attach(
        historyViewModel: ConversationHistoryViewModel?,
        sendViewModel: ConversationSendViewModel?,
        selectionViewModel: BorrowerConversationSelectionViewModel?,
        contactsLifecycleViewModel: BorrowerContactsLifecycleViewModel?,
    ) {
        if (historyViewModel != null) attachedHistory = historyViewModel
        if (sendViewModel != null) attachedSend = sendViewModel
        if (selectionViewModel != null) attachedSelection = selectionViewModel
        if (contactsLifecycleViewModel != null) attachedContactsLifecycle = contactsLifecycleViewModel
    }

    private fun handleSessionState(latest: SessionState) {
        val liveKey = latest.activeBorrowerKey()
        val sessionChanged = liveKey != observedBorrowerKey
        val threadMismatch = activeThread?.let { it.key != liveKey } == true
        if (!sessionChanged && !threadMismatch) return

        observedBorrowerKey = liveKey
        clearForOwnerLoss()
    }

    private fun closeKeepingOwnerGuard(
        liveKey: SessionKey,
        clearB1AndBridge: Boolean,
    ) {
        val closing = activeThread
        activeThread = null
        begunOpenGeneration = 0L
        activeDiscardDraftPrompt = null

        attachedHistory?.open(liveKey, null)
        attachedSend?.open(liveKey, null)
        if (clearB1AndBridge && closing != null) {
            attachedSelection?.close(closing.key, closing.applicationId, closing.conversationType)
            attachedContactsLifecycle?.bridge?.clear(closing.selectionToken)
        }
    }

    private fun clearForOwnerLoss() {
        activeThread = null
        begunOpenGeneration = 0L
        activeDiscardDraftPrompt = null

        attachedHistory?.open(null, null)
        attachedSend?.open(null, null)
    }
}

@Composable
internal fun BorrowerConversationThreadConnector(
    thread: ActiveBorrowerThread,
    selection: ContactsSelection,
    threadLifecycleViewModel: BorrowerConversationThreadLifecycleViewModel,
    contactsLifecycleViewModel: BorrowerContactsLifecycleViewModel,
    authenticatedState: SessionState.Authenticated,
    sessionOwner: SessionOwner,
    statusOpenOwner: () -> SessionKey?,
    statusState: () -> ApplicationStatusUiState,
    selectionViewModel: BorrowerConversationSelectionViewModel,
    modifier: Modifier = Modifier,
    contactsViewModel: MessagingContactsViewModel = hiltViewModel(),
    historyViewModel: ConversationHistoryViewModel = hiltViewModel(),
    sendViewModel: ConversationSendViewModel = hiltViewModel(),
) {
    val liveSessionState by sessionOwner.sessionState.collectAsStateWithLifecycle()
    val contactsState by contactsViewModel.state.collectAsStateWithLifecycle()
    val selectionState by selectionViewModel.state.collectAsStateWithLifecycle()
    val historyState by historyViewModel.state.collectAsStateWithLifecycle()
    val sendState by sendViewModel.state.collectAsStateWithLifecycle()
    val pendingConfirmedReceipt by sendViewModel.pendingConfirmedReceipt.collectAsStateWithLifecycle()

    val currentAuthenticatedState = rememberUpdatedState(authenticatedState)
    val currentStatusOpenOwner = rememberUpdatedState(statusOpenOwner)
    val currentStatusState = rememberUpdatedState(statusState)
    val currentContactsGate = contactsLifecycleViewModel.gate

    LaunchedEffect(
        thread.openGeneration,
        threadLifecycleViewModel,
        historyViewModel,
        sendViewModel,
        selectionViewModel,
        contactsLifecycleViewModel,
    ) {
        threadLifecycleViewModel.beginActiveThread(
            thread = thread,
            authenticatedState = currentAuthenticatedState.value,
            sessionOwner = sessionOwner,
            contactsGate = currentContactsGate,
            statusOpenOwner = currentStatusOpenOwner.value(),
            statusState = currentStatusState.value(),
            contactsState = contactsViewModel.state.value,
            selectionViewModel = selectionViewModel,
            contactsLifecycleViewModel = contactsLifecycleViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
    }

    LaunchedEffect(
        thread.openGeneration,
        liveSessionState,
        contactsState,
        selectionState,
        historyState,
        sendState,
        pendingConfirmedReceipt,
    ) {
        threadLifecycleViewModel.syncLiveThread(
            thread = thread,
            authenticatedState = currentAuthenticatedState.value,
            sessionOwner = sessionOwner,
            contactsGate = currentContactsGate,
            statusOpenOwner = currentStatusOpenOwner.value(),
            statusState = currentStatusState.value(),
            contactsState = contactsState,
            selectionViewModel = selectionViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
    }

    val handleBack: () -> Unit = {
        threadLifecycleViewModel.requestBack(
            thread = thread,
            authenticatedState = currentAuthenticatedState.value,
            sessionOwner = sessionOwner,
            contactsGate = currentContactsGate,
            statusOpenOwner = currentStatusOpenOwner.value(),
            statusState = currentStatusState.value(),
            contactsState = contactsViewModel.state.value,
            selectionViewModel = selectionViewModel,
            contactsLifecycleViewModel = contactsLifecycleViewModel,
            historyViewModel = historyViewModel,
            sendViewModel = sendViewModel,
        )
    }

    BackHandler(enabled = true, onBack = handleBack)

    val scopeValid = thread.selectionToken === selection.token &&
        isBorrowerThreadScopeValid(
            expectedKey = thread.key,
            expectedAppId = thread.applicationId,
            expectedType = thread.conversationType,
            expectedConversationId = thread.conversationId,
            expectedSelectionToken = thread.selectionToken,
            authenticatedState = authenticatedState,
            sessionOwner = sessionOwner,
            contactsGate = currentContactsGate,
            statusOpenOwner = statusOpenOwner(),
            statusState = statusState(),
            contactsState = contactsState,
            selectionState = selectionState,
        )
    val ownsHistory = historyViewModel.owns(thread.historyOwner, historyState)
    val ownsSend = sendViewModel.owns(thread.sendOwner, sendState)
    val hasPendingConfirmedReceipt = pendingConfirmedReceipt?.owner == thread.sendOwner

    if (scopeValid && ownsHistory && ownsSend) {
        Surface(modifier = modifier.fillMaxSize()) {
            ConversationThreadPane(
                owner = thread.key,
                conversationId = thread.conversationId,
                history = mapHistoryToThreadHistory(
                    expected = thread,
                    state = historyState,
                    hasPendingConfirmedReceipt = hasPendingConfirmedReceipt,
                ),
                draft = sendState.draft,
                composerStatus = mapSendStatusToComposerStatus(sendState.status),
                onDraftChange = { updated ->
                    threadLifecycleViewModel.updateDraft(
                        thread = thread,
                        draft = updated,
                        authenticatedState = currentAuthenticatedState.value,
                        sessionOwner = sessionOwner,
                        contactsGate = currentContactsGate,
                        statusOpenOwner = currentStatusOpenOwner.value(),
                        statusState = currentStatusState.value(),
                        contactsState = contactsViewModel.state.value,
                        selectionViewModel = selectionViewModel,
                        historyViewModel = historyViewModel,
                        sendViewModel = sendViewModel,
                    )
                },
                onSend = {
                    threadLifecycleViewModel.send(
                        thread = thread,
                        authenticatedState = currentAuthenticatedState.value,
                        sessionOwner = sessionOwner,
                        contactsGate = currentContactsGate,
                        statusOpenOwner = currentStatusOpenOwner.value(),
                        statusState = currentStatusState.value(),
                        contactsState = contactsViewModel.state.value,
                        selectionViewModel = selectionViewModel,
                        historyViewModel = historyViewModel,
                        sendViewModel = sendViewModel,
                    )
                },
                onRefresh = {
                    threadLifecycleViewModel.refreshHistory(
                        thread = thread,
                        authenticatedState = currentAuthenticatedState.value,
                        sessionOwner = sessionOwner,
                        contactsGate = currentContactsGate,
                        statusOpenOwner = currentStatusOpenOwner.value(),
                        statusState = currentStatusState.value(),
                        contactsState = contactsViewModel.state.value,
                        selectionViewModel = selectionViewModel,
                        historyViewModel = historyViewModel,
                        sendViewModel = sendViewModel,
                    )
                },
                onBack = handleBack,
                modifier = Modifier.fillMaxSize(),
            )
        }

        val discardPrompt = threadLifecycleViewModel.activeDiscardDraftPrompt
        if (discardPrompt != null && discardPrompt.thread.matchesExact(thread)) {
            AlertDialog(
                onDismissRequest = {
                    threadLifecycleViewModel.keepEditingDraft(prompt = discardPrompt)
                },
                title = { Text(text = stringResource(R.string.conversation_thread_discard_title)) },
                text = { Text(text = stringResource(R.string.conversation_thread_discard_message)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            threadLifecycleViewModel.confirmDiscardAndLeave(
                                prompt = discardPrompt,
                                authenticatedState = currentAuthenticatedState.value,
                                sessionOwner = sessionOwner,
                                contactsGate = currentContactsGate,
                                statusOpenOwner = currentStatusOpenOwner.value(),
                                statusState = currentStatusState.value(),
                                contactsState = contactsViewModel.state.value,
                                selectionViewModel = selectionViewModel,
                                contactsLifecycleViewModel = contactsLifecycleViewModel,
                                historyViewModel = historyViewModel,
                                sendViewModel = sendViewModel,
                            )
                        },
                    ) {
                        Text(text = stringResource(R.string.conversation_thread_discard_confirm))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            threadLifecycleViewModel.keepEditingDraft(prompt = discardPrompt)
                        },
                    ) {
                        Text(text = stringResource(R.string.conversation_thread_discard_keep))
                    }
                },
            )
        }
    }
}
