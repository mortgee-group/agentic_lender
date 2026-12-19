package com.mortgee.al_mobile.ui.loan

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionViewModel
import com.mortgee.al_mobile.ui.messaging.ConversationStartViewModel
import com.mortgee.al_mobile.ui.messaging.MessagingContactsViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal fun SessionState.activeBorrowerKey(): SessionKey? {
    val authenticated = this as? SessionState.Authenticated ?: return null
    if (authenticated.role != BackendRole.BORROWER) return null
    if (authenticated.key.uid.isBlank() || authenticated.uid != authenticated.key.uid) return null
    if (authenticated.key.generation <= 0L) return null
    return authenticated.key
}

internal fun closeStartForSelection(
    startViewModel: ConversationStartViewModel,
    liveBorrowerKey: SessionKey?,
    owner: SessionKey,
    applicationId: String,
) {
    val currentStart = startViewModel.state.value
    if (liveBorrowerKey == null) {
        startViewModel.open(null, null)
    } else if (
        (currentStart.key == owner && currentStart.appId == applicationId) ||
        (currentStart.key != null && currentStart.key != liveBorrowerKey)
    ) {
        startViewModel.open(liveBorrowerKey, null)
    }
}

/**
 * Retained in-memory lifecycle controller for borrower contacts selection ([ContactsSelectionGate])
 * and the contacts-to-conversation start/verification bridge ([ContactsConversationBridge]).
 *
 * Scoped to the current Nav/ViewModelStore so same-owner activity/configuration recreation
 * preserves the open selection token and any in-flight start/selection state without placing
 * identifiers or drafts in SavedState (no claim of process-death survival).
 *
 * Observes the authoritative [SessionOwner.sessionState] in [viewModelScope] so owner loss,
 * account/generation switch, or non-borrower transition invalidates the active selection and
 * clears any already-attached contacts, start, and B1 selection ViewModels once even when UI
 * is unmounted.
 *
 * BLOCKING B2c seam note: `ConversationHistoryViewModel` and `ConversationSendViewModel` are not
 * mounted by `LoanApplicationRoute` and are intentionally not instantiated here. Neither ViewModel
 * observes [SessionOwner] directly, and `AppNavigation` shares the Activity `ViewModelStore` across
 * `key(authenticatedState.key)` swaps. Before B2c mounts history/send ViewModels, a root/retained
 * authenticated session observer (or per-[SessionKey] `ViewModelStore` teardown) must guarantee
 * `open(null, null)` cleanup on offscreen owner loss before any new owner mounts.
 */
@HiltViewModel
class BorrowerContactsLifecycleViewModel internal constructor(
    private val sessions: StateFlow<SessionState>,
) : ViewModel() {

    @Inject
    constructor(sessionOwner: SessionOwner) : this(sessionOwner.sessionState)

    internal val gate = ContactsSelectionGate()
    internal val bridge = ContactsConversationBridge()

    private var observedBorrowerKey: SessionKey? = sessions.value.activeBorrowerKey()
    private var preparedSelectionToken: Any? = null
    private var attachedContacts: MessagingContactsViewModel? = null
    private var attachedStart: ConversationStartViewModel? = null
    private var attachedSelection: BorrowerConversationSelectionViewModel? = null

    init {
        viewModelScope.launch {
            sessions.collect { latest ->
                handleSessionState(latest)
            }
        }
    }

    @MainThread
    internal fun openSelection(
        owner: SessionKey,
        applicationId: String,
    ): ContactsSelection? {
        handleSessionState(sessions.value)
        val liveBorrowerKey = sessions.value.activeBorrowerKey()
        if (liveBorrowerKey != owner || applicationId.isBlank()) return null
        invalidateActiveSelection(liveBorrowerKey)
        return gate.open(owner = owner, applicationId = applicationId)
    }

    /**
     * Prepares newly opened [selection] once per open token. Re-invocation for the same retained
     * token (e.g., configuration recreation) is a no-op so in-flight start/selection state is
     * preserved.
     */
    @MainThread
    internal fun prepareSelection(
        selection: ContactsSelection,
        contactsViewModel: MessagingContactsViewModel,
        startViewModel: ConversationStartViewModel? = null,
        selectionViewModel: BorrowerConversationSelectionViewModel? = null,
    ): Boolean {
        attach(
            contactsViewModel = contactsViewModel,
            startViewModel = startViewModel,
            selectionViewModel = selectionViewModel,
        )
        handleSessionState(sessions.value)
        if (!gate.isCurrent(selection)) return false
        val liveBorrowerKey = sessions.value.activeBorrowerKey()
        if (liveBorrowerKey != selection.owner) {
            invalidateActiveSelection(liveBorrowerKey)
            return false
        }
        if (preparedSelectionToken === selection.token) return false

        preparedSelectionToken = selection.token
        contactsViewModel.open(selection.owner, selection.applicationId)
        if (startViewModel != null && selectionViewModel != null) {
            bridge.clearAll()
            selectionViewModel.close()
            startViewModel.open(selection.owner, selection.applicationId)
        }
        return true
    }

    /**
     * Synchronizes host route scope without dropping the active selection on transient status
     * reloads ([ApplicationStatusUiState.Loading] / [ApplicationStatusUiState.Failed]).
     * Invalidates once on true scope transitions (owner/role loss, loan form open, status screen
     * closed, or known loaded row removal).
     */
    @MainThread
    internal fun syncHostScope(
        currentOwner: SessionKey,
        isBorrower: Boolean,
        isLoanFormOpen: Boolean,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        startViewModel: ConversationStartViewModel? = null,
        selectionViewModel: BorrowerConversationSelectionViewModel? = null,
    ) {
        attach(
            contactsViewModel = null,
            startViewModel = startViewModel,
            selectionViewModel = selectionViewModel,
        )
        handleSessionState(sessions.value)

        val liveBorrowerKey = sessions.value.activeBorrowerKey()
        if (startViewModel != null && selectionViewModel != null) {
            if (liveBorrowerKey == null) {
                startViewModel.open(null, null)
                selectionViewModel.close()
            } else if (startViewModel.state.value.key != liveBorrowerKey) {
                startViewModel.open(liveBorrowerKey, null)
            }
        }

        val active = gate.current ?: return
        val rowRemoved = statusState is ApplicationStatusUiState.Loaded &&
            statusState.owner == active.owner &&
            statusState.rows.none { it.applicationId == active.applicationId }
        val scopeInvalid = !isBorrower ||
            currentOwner != active.owner ||
            liveBorrowerKey != active.owner ||
            isLoanFormOpen ||
            statusOpenOwner != active.owner ||
            rowRemoved
        if (scopeInvalid) {
            invalidateActiveSelection(liveBorrowerKey)
        }
    }

    @MainThread
    internal fun closeSelection(selection: ContactsSelection): Boolean =
        gate.close(selection) { owner, applicationId ->
            clearAfterGateClose(
                selectionToken = selection.token,
                owner = owner,
                applicationId = applicationId,
                liveBorrowerKey = sessions.value.activeBorrowerKey(),
            )
        }

    override fun onCleared() {
        invalidateActiveSelection(liveBorrowerKey = null)
        attachedContacts = null
        attachedStart = null
        attachedSelection = null
        super.onCleared()
    }

    private fun attach(
        contactsViewModel: MessagingContactsViewModel?,
        startViewModel: ConversationStartViewModel?,
        selectionViewModel: BorrowerConversationSelectionViewModel?,
    ) {
        if (contactsViewModel != null) {
            attachedContacts = contactsViewModel
        }
        if (startViewModel != null) {
            attachedStart = startViewModel
        }
        if (selectionViewModel != null) {
            attachedSelection = selectionViewModel
        }
    }

    private fun handleSessionState(latest: SessionState) {
        val liveBorrowerKey = latest.activeBorrowerKey()
        val sessionChanged = liveBorrowerKey != observedBorrowerKey
        val activeMismatch = gate.current?.let { it.owner != liveBorrowerKey } == true
        if (!sessionChanged && !activeMismatch) return

        observedBorrowerKey = liveBorrowerKey
        invalidateActiveSelection(liveBorrowerKey)
        if (sessionChanged) {
            bridge.clearAll()
            attachedSelection?.close()
            attachedStart?.open(liveBorrowerKey, null)
        }
    }

    private fun invalidateActiveSelection(liveBorrowerKey: SessionKey?) {
        val active = gate.current
        if (active != null) {
            gate.close(active) { owner, applicationId ->
                clearAfterGateClose(
                    selectionToken = active.token,
                    owner = owner,
                    applicationId = applicationId,
                    liveBorrowerKey = liveBorrowerKey,
                )
            }
        } else {
            preparedSelectionToken = null
            bridge.clearAll()
        }
    }

    private fun clearAfterGateClose(
        selectionToken: Any,
        owner: SessionKey,
        applicationId: String,
        liveBorrowerKey: SessionKey?,
    ) {
        if (preparedSelectionToken === selectionToken) {
            preparedSelectionToken = null
        }
        bridge.clear(selectionToken)
        attachedContacts?.close(owner, applicationId)
        attachedSelection?.close(owner, applicationId)
        attachedStart?.let { startVm ->
            closeStartForSelection(
                startViewModel = startVm,
                liveBorrowerKey = liveBorrowerKey,
                owner = owner,
                applicationId = applicationId,
            )
        }
    }
}
