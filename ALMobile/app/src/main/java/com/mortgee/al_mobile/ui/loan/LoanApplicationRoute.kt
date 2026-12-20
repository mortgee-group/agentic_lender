package com.mortgee.al_mobile.ui.loan

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.model.LoanField
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.landing.AuthenticatedLandingScreen
import com.mortgee.al_mobile.ui.reviews.ReviewRoute
import com.mortgee.al_mobile.ui.reviews.ReviewRouteViewModel
import com.mortgee.al_mobile.ui.messaging.AuthorizedConversationSelection
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionState
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionViewModel
import com.mortgee.al_mobile.ui.messaging.ContactsStatus
import com.mortgee.al_mobile.ui.messaging.ConversationStartUiState
import com.mortgee.al_mobile.ui.messaging.ConversationStartViewModel
import com.mortgee.al_mobile.ui.messaging.MessagingContactsPane
import com.mortgee.al_mobile.ui.messaging.MessagingContactsUiState
import com.mortgee.al_mobile.ui.messaging.MessagingContactsViewModel
import com.mortgee.al_mobile.ui.messaging.StartStatus
import com.mortgee.al_mobile.ui.note.TokenizationNoteRoute
import com.mortgee.al_mobile.ui.note.TokenizationNoteRouteViewModel
import com.mortgee.al_mobile.ui.note.eligibleTokenizationScope
import com.mortgee.al_mobile.ui.support.SupportBack
import com.mortgee.al_mobile.ui.support.SupportRoute
import com.mortgee.al_mobile.ui.support.SupportViewModel
import com.mortgee.al_mobile.ui.valuation.PropertyValuationRoute
import com.mortgee.al_mobile.ui.payment.AppraisalPaymentRoute
import com.mortgee.al_mobile.ui.payment.AppraisalPaymentRouteViewModel
import com.mortgee.al_mobile.ui.payment.eligibleAppraisalScope

internal class ContactsSelection(
    val owner: SessionKey,
    val applicationId: String,
    val token: Any = Any(),
)

internal class ContactsSelectionGate {
    var current by mutableStateOf<ContactsSelection?>(null)
        private set

    fun open(owner: SessionKey, applicationId: String): ContactsSelection {
        val selection = ContactsSelection(owner = owner, applicationId = applicationId)
        current = selection
        return selection
    }

    fun activeFor(
        owner: SessionKey,
        isBorrower: Boolean,
        statusOpenOwner: SessionKey?,
    ): ContactsSelection? = current?.takeIf {
        isBorrower && it.owner == owner && statusOpenOwner == owner
    }

    fun isCurrent(selection: ContactsSelection): Boolean =
        current?.token === selection.token

    fun retry(
        selection: ContactsSelection,
        currentOwner: SessionKey,
        isBorrower: Boolean,
        statusOpenOwner: SessionKey?,
        onRetry: (SessionKey, String) -> Unit,
    ): Boolean {
        val active = activeFor(
            owner = currentOwner,
            isBorrower = isBorrower,
            statusOpenOwner = statusOpenOwner,
        ) ?: return false
        if (active.token !== selection.token) return false
        onRetry(selection.owner, selection.applicationId)
        return true
    }

    fun close(
        selection: ContactsSelection,
        onClose: (SessionKey, String) -> Unit,
    ): Boolean {
        if (current?.token !== selection.token) return false
        current = null
        onClose(selection.owner, selection.applicationId)
        return true
    }
}

internal fun LoanDraft.hasUnsavedChanges(): Boolean =
    hasDebt != null || values.values.any { it.isNotBlank() }

private fun MessagingContactsUiState.verifiedConversationTypes(
    owner: SessionKey,
    applicationId: String,
): List<ConversationType> {
    if (this.owner != owner || this.applicationId != applicationId) return emptyList()
    val available = status as? ContactsStatus.Available ?: return emptyList()
    return available.contacts.mapNotNull { contact ->
        when {
            contact.role == "broker" && contact.conversationType == ConversationType.BROKER.name ->
                ConversationType.BROKER
            contact.role == "underwriter" && contact.conversationType == ConversationType.UNDERWRITER.name ->
                ConversationType.UNDERWRITER
            else -> null
        }
    }
}

internal class ContactsConversationBridge {
    private data class Attempt(
        val selectionToken: Any,
        val owner: SessionKey,
        val applicationId: String,
        val conversationType: ConversationType,
        val consumedRouteId: Long? = null,
        val selectedForVerification: Boolean = false,
        val delivered: Boolean = false,
    )

    private var activeAttempt by mutableStateOf<Attempt?>(null)

    fun isDeliveredFor(selectionToken: Any): Boolean {
        val attempt = activeAttempt ?: return false
        return attempt.selectionToken === selectionToken && attempt.delivered
    }

    private fun verifiedTypesForScope(
        selection: ContactsSelection,
        conversationType: ConversationType,
        gate: ContactsSelectionGate,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
    ): List<ConversationType>? {
        val liveKey = sessionOwner.sessionState.value.activeBorrowerKey() ?: return null
        if (liveKey != selection.owner) return null
        if (authenticatedState.role != BackendRole.BORROWER || authenticatedState.key != selection.owner) {
            return null
        }
        if (selection.applicationId.isBlank()) return null
        val active = gate.activeFor(liveKey, isBorrower = true, statusOpenOwner = statusOpenOwner)
            ?: return null
        if (active.token !== selection.token) return null
        val loadedStatuses = statusState as? ApplicationStatusUiState.Loaded ?: return null
        if (loadedStatuses.owner != selection.owner ||
            loadedStatuses.rows.none { it.applicationId == selection.applicationId }
        ) {
            return null
        }
        val verifiedAllowedTypes = contactsState.verifiedConversationTypes(
            owner = selection.owner,
            applicationId = selection.applicationId,
        )
        return verifiedAllowedTypes.takeIf { conversationType in it }
    }

    fun startConversation(
        selection: ContactsSelection,
        chosenType: ConversationType,
        gate: ContactsSelectionGate,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        startViewModel: ConversationStartViewModel,
        selectionViewModel: BorrowerConversationSelectionViewModel,
    ): Boolean {
        val verifiedAllowedTypes = verifiedTypesForScope(
            selection, chosenType, gate, authenticatedState, sessionOwner,
            statusOpenOwner, statusState, contactsState,
        ) ?: return false

        val existing = activeAttempt
        if (existing != null && existing.selectionToken === selection.token && existing.delivered) {
            return false
        }

        val startState = startViewModel.state.value
        if (startState.key != selection.owner || startState.appId != selection.applicationId) {
            return false
        }
        if (startState.status == StartStatus.Starting || startState.status is StartStatus.Confirmed) {
            return false
        }
        if (chosenType in startState.unresolvedTypes) return false

        val selectionState = selectionViewModel.state.value
        if (selectionState is BorrowerConversationSelectionState.Loading ||
            selectionState is BorrowerConversationSelectionState.Authorized ||
            selectionState is BorrowerConversationSelectionState.Unconfirmed
        ) {
            return false
        }

        if (selectionState is BorrowerConversationSelectionState.Denied ||
            selectionState is BorrowerConversationSelectionState.MetadataMismatch
        ) {
            selectionViewModel.close(selection.owner, selection.applicationId)
        }

        val attempt = Attempt(
            selectionToken = selection.token,
            owner = selection.owner,
            applicationId = selection.applicationId,
            conversationType = chosenType,
        )
        activeAttempt = attempt
        startViewModel.activate(
            expectedKey = selection.owner,
            expectedAppId = selection.applicationId,
            verifiedAllowedTypes = verifiedAllowedTypes,
            chosenType = chosenType,
        )
        val postStart = startViewModel.state.value
        val retained = postStart.key == selection.owner &&
            postStart.appId == selection.applicationId &&
            postStart.chosenType == chosenType &&
            (postStart.status == StartStatus.Starting || postStart.status is StartStatus.Confirmed)
        if (!retained) {
            if (activeAttempt === attempt) {
                activeAttempt = null
            }
            return false
        }
        return true
    }

    fun handleStartConfirmed(
        selection: ContactsSelection,
        gate: ContactsSelectionGate,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsViewModel: MessagingContactsViewModel,
        startViewModel: ConversationStartViewModel,
        selectionViewModel: BorrowerConversationSelectionViewModel,
    ): Boolean {
        val attempt = activeAttempt ?: return false
        if (attempt.selectionToken !== selection.token ||
            attempt.owner != selection.owner ||
            attempt.applicationId != selection.applicationId ||
            attempt.selectedForVerification ||
            attempt.delivered
        ) {
            return false
        }

        val startState = startViewModel.state.value
        val confirmed = startState.status as? StartStatus.Confirmed ?: return false
        if (startState.key != selection.owner ||
            startState.appId != selection.applicationId ||
            startState.chosenType != attempt.conversationType ||
            attempt.consumedRouteId == confirmed.routeId
        ) {
            return false
        }

        verifiedTypesForScope(
            selection, attempt.conversationType, gate, authenticatedState, sessionOwner,
            statusOpenOwner, statusState, contactsViewModel.state.value,
        ) ?: return false

        val pending = attempt.copy(consumedRouteId = confirmed.routeId)
        activeAttempt = pending
        val accepted = selectionViewModel.select(
            expectedKey = selection.owner,
            expectedAppId = selection.applicationId,
            expectedType = attempt.conversationType,
            startViewModel = startViewModel,
            contactsState = contactsViewModel.state,
        )
        if (accepted) {
            if (activeAttempt === pending) {
                activeAttempt = pending.copy(selectedForVerification = true)
            }
        } else if (activeAttempt === pending) {
            activeAttempt = null
        }
        return accepted
    }

    fun handleAuthorized(
        selection: ContactsSelection,
        gate: ContactsSelectionGate,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsState: MessagingContactsUiState,
        selectionViewModel: BorrowerConversationSelectionViewModel,
        onConversationAuthorized: (AuthorizedConversationSelection) -> Unit,
    ): Boolean {
        val attempt = activeAttempt ?: return false
        if (attempt.selectionToken !== selection.token ||
            !attempt.selectedForVerification ||
            attempt.delivered
        ) {
            return false
        }

        val authorized = (selectionViewModel.state.value as? BorrowerConversationSelectionState.Authorized)
            ?.selection ?: return false
        if (authorized.key != selection.owner ||
            authorized.applicationId != selection.applicationId ||
            authorized.conversationType != attempt.conversationType
        ) {
            return false
        }

        verifiedTypesForScope(
            selection, authorized.conversationType, gate, authenticatedState, sessionOwner,
            statusOpenOwner, statusState, contactsState,
        ) ?: return false

        activeAttempt = attempt.copy(delivered = true)
        onConversationAuthorized(authorized)
        return true
    }

    fun retryVerification(
        selection: ContactsSelection,
        gate: ContactsSelectionGate,
        authenticatedState: SessionState.Authenticated,
        sessionOwner: SessionOwner,
        statusOpenOwner: SessionKey?,
        statusState: ApplicationStatusUiState,
        contactsViewModel: MessagingContactsViewModel,
        selectionViewModel: BorrowerConversationSelectionViewModel,
    ): Boolean {
        val attempt = activeAttempt ?: return false
        if (attempt.selectionToken !== selection.token ||
            !attempt.selectedForVerification ||
            attempt.delivered
        ) {
            return false
        }
        if (selectionViewModel.state.value != BorrowerConversationSelectionState.Unconfirmed) {
            return false
        }

        verifiedTypesForScope(
            selection, attempt.conversationType, gate, authenticatedState, sessionOwner,
            statusOpenOwner, statusState, contactsViewModel.state.value,
        ) ?: return false

        return selectionViewModel.retry(contactsViewModel.state)
    }

    fun clear(selectionToken: Any) {
        if (activeAttempt?.selectionToken === selectionToken) {
            activeAttempt = null
        }
    }

    fun clearAll() {
        activeAttempt = null
    }
}

/** Stateless landing-only forwarding. The authenticated parent owns destination selection. */
@Composable
internal fun BorrowerLandingContent(
    authenticatedState: SessionState.Authenticated,
    liveBorrowerKey: SessionKey?,
    onSignOut: (() -> Unit)?,
    onStartLoanApplication: () -> Unit,
    onViewApplicationStatuses: () -> Unit,
    modifier: Modifier = Modifier,
    onRateService: (() -> Unit)? = null,
    onCheckPropertyValue: (() -> Unit)? = null,
    onOpenSupport: (() -> Unit)? = null,
) {
    val key = authenticatedState.key
    val currentBorrower = liveBorrowerKey == key && authenticatedState.activeBorrowerKey() == key
    AuthenticatedLandingScreen(
        authenticatedState = authenticatedState,
        onSignOut = onSignOut,
        onStartLoanApplication = onStartLoanApplication,
        onViewApplicationStatuses = onViewApplicationStatuses,
        onRateService = onRateService?.takeIf { currentBorrower },
        onCheckPropertyValue = onCheckPropertyValue?.takeIf { currentBorrower },
        onOpenSupport = onOpenSupport?.takeIf { currentBorrower },
        modifier = modifier,
    )
}

@Composable
fun LoanApplicationRoute(
    authenticatedState: SessionState.Authenticated,
    onSignOut: (() -> Unit)?,
    modifier: Modifier = Modifier,
    viewModel: LoanApplicationViewModel = hiltViewModel(),
    sessionOwner: SessionOwner? = null,
    onConversationAuthorized: ((AuthorizedConversationSelection) -> Unit)? = null,
    payslipCameraFlow: PayslipCameraFlow? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val key = authenticatedState.key

    val localThreadEnabled = sessionOwner != null &&
        onConversationAuthorized == null &&
        authenticatedState.role == BackendRole.BORROWER
    val messagingBridgeEnabled = sessionOwner != null &&
        (onConversationAuthorized != null || localThreadEnabled)
    val contactsLifecycleViewModel: BorrowerContactsLifecycleViewModel = hiltViewModel()
    val statusViewModel: ApplicationStatusViewModel = hiltViewModel()
    val noteViewModel: TokenizationNoteRouteViewModel? = if (sessionOwner != null) {
        hiltViewModel()
    } else null
    val noteSelection = noteViewModel?.hostSelection?.current?.collectAsStateWithLifecycle()?.value
    val paymentViewModel: AppraisalPaymentRouteViewModel? = if (sessionOwner != null) {
        hiltViewModel()
    } else null
    val paymentSelection = paymentViewModel?.selection?.current?.collectAsStateWithLifecycle()?.value
    val startViewModel: ConversationStartViewModel? = if (messagingBridgeEnabled) {
        hiltViewModel()
    } else {
        null
    }
    val selectionViewModel: BorrowerConversationSelectionViewModel? = if (messagingBridgeEnabled) {
        hiltViewModel()
    } else {
        null
    }
    val threadLifecycleViewModel: BorrowerConversationThreadLifecycleViewModel? = if (localThreadEnabled) {
        hiltViewModel()
    } else {
        null
    }
    val liveSessionState: SessionState? = if (sessionOwner != null) {
        sessionOwner.sessionState.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val liveBorrowerKey = liveSessionState?.activeBorrowerKey()
    val openOwner by statusViewModel.openOwner.collectAsStateWithLifecycle()
    val statuses by statusViewModel.state.collectAsStateWithLifecycle()
    val isLoanFormOpen = state.phase != LoanPhase.CLOSED && state.owner == key
    val isBorrower = authenticatedState.role == BackendRole.BORROWER &&
        (sessionOwner == null || liveBorrowerKey == key)

    val noteHostAvailable = isBorrower && !isLoanFormOpen && paymentSelection == null &&
        contactsLifecycleViewModel.gate.activeFor(key, isBorrower, openOwner) == null
    val activeNote = noteSelection?.takeIf { selection ->
        eligibleTokenizationScope(key, liveSessionState, openOwner, statuses,
            selection.scope.applicationId, noteHostAvailable) == selection.scope
    }
    LaunchedEffect(noteSelection, activeNote, noteViewModel) {
        if (noteSelection != null && activeNote == null) {
            noteViewModel?.closeSelection(noteSelection)
        }
    }

    // Keep this lifecycle-scoped instance above the conditional review destination.
    val reviewViewModel: ReviewRouteViewModel? = if (sessionOwner != null && isBorrower) {
        hiltViewModel()
    } else null

    // Scope support alongside review, not inside a disposable destination. A pending
    // or uncertain request remains locked in the same owner's ViewModel upon leaving.
    val supportViewModel: SupportViewModel? = if (sessionOwner != null && isBorrower) {
        hiltViewModel()
    } else null
    val supportDraft = supportViewModel?.state?.collectAsStateWithLifecycle()?.value
    val supportAvailable = supportDraft != null && supportViewModel?.owns(key, supportDraft) == true

    val canOpenAuxiliary = BorrowerLandingDestinationGate.canAuthorize(
        expectedOwner = key,
        authenticatedState = authenticatedState,
        liveSessionState = liveSessionState,
        hasLiveSessionOwner = sessionOwner != null,
    )
    val landingGate = remember(key, sessionOwner, canOpenAuxiliary, isLoanFormOpen, openOwner == key) {
        BorrowerLandingDestinationGate(expectedOwner = key)
    }
    DisposableEffect(landingGate) {
        onDispose { landingGate.discard() }
    }
    val landingSnapshot by landingGate.state.collectAsStateWithLifecycle()
    val landingIdle = landingSnapshot as? LandingDestinationState.Idle
    val activeDestination = landingGate.activeIfEligible(
        authenticatedState = authenticatedState,
        liveSessionState = liveSessionState,
        hasLiveSessionOwner = sessionOwner != null,
        isLoanFormOpen = isLoanFormOpen,
        isStatusOpen = openOwner == key,
        current = landingSnapshot,
    )
    LaunchedEffect(landingGate, authenticatedState, liveSessionState, isLoanFormOpen, openOwner) {
        landingGate.reconcile(
            authenticatedState = authenticatedState,
            liveSessionState = liveSessionState,
            hasLiveSessionOwner = sessionOwner != null,
            isLoanFormOpen = isLoanFormOpen,
            isStatusOpen = openOwner == key,
        )
    }

    val latestAuthenticatedState by rememberUpdatedState(authenticatedState)
    val latestSessionOwner by rememberUpdatedState(sessionOwner)
    val latestViewModel by rememberUpdatedState(viewModel)
    val latestStatusViewModel by rememberUpdatedState(statusViewModel)
    val latestSupportViewModel by rememberUpdatedState(supportViewModel)

    fun liveLoanIsOpen(): Boolean = latestViewModel.state.value.let {
        it.phase != LoanPhase.CLOSED && it.owner == key
    }

    fun openAuxiliary(destination: LandingDestination) {
        val idle = landingIdle ?: return
        val owner = latestSessionOwner
        if (owner !== sessionOwner) return
        if (destination == LandingDestination.SUPPORT) {
            val support = latestSupportViewModel ?: return
            if (support !== supportViewModel || !support.owns(key, support.state.value)) return
        }
        landingGate.tryOpen(
            expectedIdle = idle,
            capturedOwner = key,
            destination = destination,
            authenticatedState = latestAuthenticatedState,
            liveSessionState = owner?.sessionState?.value,
            hasLiveSessionOwner = owner != null,
            isLoanFormOpen = liveLoanIsOpen(),
            isStatusOpen = latestStatusViewModel.openOwner.value == key,
        )
    }

    fun claimExistingLandingAction(): Boolean {
        val idle = landingIdle ?: return false
        val owner = latestSessionOwner
        if (owner !== sessionOwner || latestAuthenticatedState.activeBorrowerKey() != key) return false
        // Preserve the established null-session test fixture seam for loan/status, while
        // requiring a current live borrower in the real authenticated route.
        if (owner != null && owner.sessionState.value.activeBorrowerKey() != key) return false
        return landingGate.claimIdleForExistingAction(
            expectedIdle = idle,
            capturedOwner = key,
            isLoanFormOpen = liveLoanIsOpen(),
            isStatusOpen = latestStatusViewModel.openOwner.value == key,
        )
    }

    val paymentHostAvailable = isBorrower && !isLoanFormOpen && noteSelection == null &&
        contactsLifecycleViewModel.gate.activeFor(key, isBorrower, openOwner) == null
    val activePayment = paymentSelection?.takeIf { selection ->
        eligibleAppraisalScope(key, liveSessionState, openOwner, statuses,
            selection.scope.applicationId, paymentHostAvailable) == selection.scope
    }
    LaunchedEffect(paymentSelection, activePayment, paymentViewModel) {
        if (paymentSelection != null && activePayment == null) {
            paymentViewModel?.closeSelection(paymentSelection)
        }
    }

    val activePayslipFlow = if (isBorrower) payslipCameraFlow else null
    val isEditingOwnDraft = isBorrower && state.owner == key && state.phase == LoanPhase.EDITING
    val showDiscardDialogState = rememberSaveable(key) { mutableStateOf(false) }
    var showDiscardDialog by showDiscardDialogState

    LaunchedEffect(activePayslipFlow, key, isEditingOwnDraft) {
        if (activePayslipFlow != null && !isEditingOwnDraft) {
            activePayslipFlow.abandon(key)
        }
    }

    LaunchedEffect(
        contactsLifecycleViewModel,
        threadLifecycleViewModel,
        key,
        isBorrower,
        isLoanFormOpen,
        openOwner,
        statuses,
        startViewModel,
        selectionViewModel,
        liveBorrowerKey,
    ) {
        contactsLifecycleViewModel.syncHostScope(
            currentOwner = key,
            isBorrower = isBorrower,
            isLoanFormOpen = isLoanFormOpen,
            statusOpenOwner = openOwner,
            statusState = statuses,
            startViewModel = startViewModel,
            selectionViewModel = selectionViewModel,
        )
        threadLifecycleViewModel?.syncHostScope(
            currentOwner = key,
            isBorrower = isBorrower,
            isLoanFormOpen = isLoanFormOpen,
            statusOpenOwner = openOwner,
            statusState = statuses,
            contactsGate = contactsLifecycleViewModel.gate,
            selectionViewModel = selectionViewModel,
        )
    }

    if (!isLoanFormOpen) {
        if (showDiscardDialog) {
            showDiscardDialog = false
        }
        if (openOwner == key) {
            val contactsGate = contactsLifecycleViewModel.gate
            val conversationBridge = if (messagingBridgeEnabled) {
                contactsLifecycleViewModel.bridge
            } else {
                null
            }
            val activeSelection = contactsGate.activeFor(
                owner = key,
                isBorrower = isBorrower,
                statusOpenOwner = openOwner,
            )
            val activeThread = if (localThreadEnabled && activeSelection != null) {
                threadLifecycleViewModel?.activeThreadFor(activeSelection)
            } else {
                null
            }
            val close = { statusViewModel.close(key) }

            if (activeThread != null &&
                activeSelection != null &&
                sessionOwner != null &&
                selectionViewModel != null &&
                threadLifecycleViewModel != null
            ) {
                BorrowerConversationThreadConnector(
                    thread = activeThread,
                    selection = activeSelection,
                    threadLifecycleViewModel = threadLifecycleViewModel,
                    contactsLifecycleViewModel = contactsLifecycleViewModel,
                    authenticatedState = authenticatedState,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = { statusViewModel.openOwner.value },
                    statusState = { statusViewModel.state.value },
                    selectionViewModel = selectionViewModel,
                    modifier = modifier,
                )
            } else if (activePayment != null && paymentViewModel != null) {
                AppraisalPaymentRoute(
                    expected = activePayment.scope,
                    viewModel = paymentViewModel,
                    onBack = { paymentViewModel.closeSelection(activePayment) },
                    modifier = modifier,
                    isSelectionCurrent = {
                        val currentLoan = viewModel.state.value
                        val currentOpen = statusViewModel.openOwner.value
                        val hostAvailable = (currentLoan.phase == LoanPhase.CLOSED || currentLoan.owner != key) &&
                            contactsGate.activeFor(key, true, currentOpen) == null &&
                            noteViewModel?.hostSelection?.current?.value == null
                        paymentViewModel.selection.isCurrent(activePayment) &&
                            eligibleAppraisalScope(key, sessionOwner?.sessionState?.value, currentOpen,
                                statusViewModel.state.value, activePayment.scope.applicationId, hostAvailable) ==
                            activePayment.scope
                    },
                )
            } else if (activeNote != null && noteViewModel != null) {
                TokenizationNoteRoute(
                    expected = activeNote.scope,
                    routeToken = activeNote,
                    isAuthorized = { requested ->
                        val currentLoan = viewModel.state.value
                        val currentOpen = statusViewModel.openOwner.value
                        val hostAvailable = (currentLoan.phase == LoanPhase.CLOSED || currentLoan.owner != key) &&
                            contactsGate.activeFor(key, true, currentOpen) == null &&
                            paymentViewModel?.selection?.current?.value == null
                        requested == activeNote.scope && noteViewModel.hostSelection.isCurrent(activeNote) &&
                            eligibleTokenizationScope(key, sessionOwner?.sessionState?.value, currentOpen,
                                statusViewModel.state.value, activeNote.scope.applicationId, hostAvailable) ==
                            activeNote.scope
                    },
                    viewModel = noteViewModel,
                    onBack = { noteViewModel.closeSelection(activeNote) },
                    modifier = modifier,
                )
            } else {
                BackHandler(enabled = activeSelection == null, onBack = close)
                ApplicationStatusScreen(
                    state = statuses.takeIf { it.owner == key } ?: ApplicationStatusUiState.Loading(key),
                    onRetry = { statusViewModel.load(key) },
                    onBack = close,
                    modifier = modifier,
                    onOpenContacts = if (isBorrower) {
                        { applicationId ->
                            val loaded = statusViewModel.state.value as? ApplicationStatusUiState.Loaded
                            val liveSessionValid = sessionOwner == null ||
                                sessionOwner.sessionState.value.activeBorrowerKey() == key
                            if (
                                authenticatedState.role == BackendRole.BORROWER &&
                                liveSessionValid &&
                                statusViewModel.openOwner.value == key &&
                                noteViewModel?.hostSelection?.current?.value == null &&
                                paymentViewModel?.selection?.current?.value == null &&
                                loaded != null &&
                                loaded.owner == key &&
                                loaded.rows.any { it.applicationId == applicationId }
                            ) {
                                contactsLifecycleViewModel.openSelection(
                                    owner = key,
                                    applicationId = applicationId,
                                )
                            }
                        }
                    } else {
                        null
                    },
                    onOpenAppraisalPayment = if (paymentHostAvailable && paymentViewModel != null && sessionOwner != null) {
                        { applicationId ->
                            val currentLoan = viewModel.state.value
                            val currentOpen = statusViewModel.openOwner.value
                            val live = sessionOwner.sessionState.value
                            val hostAvailable = authenticatedState.role == BackendRole.BORROWER &&
                                (currentLoan.phase == LoanPhase.CLOSED || currentLoan.owner != key) &&
                                contactsGate.activeFor(key, true, currentOpen) == null &&
                                paymentViewModel.selection.current.value == null &&
                                noteViewModel?.hostSelection?.current?.value == null
                            eligibleAppraisalScope(key, live, currentOpen, statusViewModel.state.value,
                                applicationId, hostAvailable)?.let(paymentViewModel.selection::open)
                        }
                    } else null,
                    onOpenDigitalLoanNote = if (noteHostAvailable && noteViewModel != null && sessionOwner != null) {
                        { applicationId ->
                            val currentLoan = viewModel.state.value
                            val currentOpen = statusViewModel.openOwner.value
                            val live = sessionOwner.sessionState.value
                            val hostAvailable = authenticatedState.role == BackendRole.BORROWER &&
                                (currentLoan.phase == LoanPhase.CLOSED || currentLoan.owner != key) &&
                                contactsGate.activeFor(key, true, currentOpen) == null &&
                                noteViewModel.hostSelection.current.value == null &&
                                paymentViewModel?.selection?.current?.value == null
                            eligibleTokenizationScope(key, live, currentOpen, statusViewModel.state.value,
                                applicationId, hostAvailable)?.let(noteViewModel.hostSelection::open)
                        }
                    } else null,
                )

                if (activeSelection != null) {
                    val contactsViewModel: MessagingContactsViewModel = hiltViewModel()
                    val effectiveOnConversationAuthorized: ((AuthorizedConversationSelection) -> Unit)? =
                        onConversationAuthorized ?: if (
                            localThreadEnabled &&
                            sessionOwner != null &&
                            selectionViewModel != null &&
                            threadLifecycleViewModel != null
                        ) {
                            { authorized ->
                                threadLifecycleViewModel.openThread(
                                    selection = activeSelection,
                                    authorized = authorized,
                                    authenticatedState = authenticatedState,
                                    sessionOwner = sessionOwner,
                                    contactsGate = contactsGate,
                                    statusOpenOwner = statusViewModel.openOwner.value,
                                    statusState = statusViewModel.state.value,
                                    contactsState = contactsViewModel.state.value,
                                    selectionViewModel = selectionViewModel,
                                    contactsLifecycleViewModel = contactsLifecycleViewModel,
                                )
                            }
                        } else {
                            null
                        }
                    ContactsOverlay(
                        selection = activeSelection,
                        lifecycleViewModel = contactsLifecycleViewModel,
                        authenticatedState = authenticatedState,
                        currentOwner = key,
                        isBorrower = isBorrower,
                        statusOpenOwner = { statusViewModel.openOwner.value },
                        statusState = { statusViewModel.state.value },
                        sessionOwner = sessionOwner,
                        startViewModel = startViewModel,
                        selectionViewModel = selectionViewModel,
                        conversationBridge = conversationBridge,
                        onConversationAuthorized = effectiveOnConversationAuthorized,
                        viewModel = contactsViewModel,
                    )
                }
            }
        } else if (activeDestination != null) {
            androidx.compose.runtime.key(activeDestination) {
                val close = { landingGate.close(activeDestination); Unit }
                when (activeDestination.destination) {
                    LandingDestination.REVIEW -> {
                        if (reviewViewModel != null) {
                            ReviewRoute(
                                expectedOwner = activeDestination.owner,
                                viewModel = reviewViewModel,
                                onBack = close,
                                modifier = modifier,
                            )
                        }
                    }
                    LandingDestination.VALUATION -> PropertyValuationRoute(
                        expectedOwner = activeDestination.owner,
                        onBack = close,
                        modifier = modifier,
                    )
                    LandingDestination.SUPPORT -> {
                        if (supportViewModel != null) {
                            SupportRoute(
                                expectedOwner = activeDestination.owner,
                                onBack = {
                                    val draft = supportViewModel.state.value
                                    // SupportRoute owns discard decisions; recheck current
                                    // draft before accepting its explicit close callback.
                                    if (!supportViewModel.owns(activeDestination.owner, draft) ||
                                        supportViewModel.back(activeDestination.owner, draft) == SupportBack.Leave
                                    ) {
                                        close()
                                    }
                                },
                                modifier = modifier,
                                viewModel = supportViewModel,
                            )
                        }
                    }
                }
            }
        } else {
            BorrowerLandingContent(
                authenticatedState = authenticatedState,
                liveBorrowerKey = liveBorrowerKey,
                onSignOut = onSignOut,
                onStartLoanApplication = {
                    if (claimExistingLandingAction()) {
                        showDiscardDialog = false
                        activePayslipFlow?.abandon(key)
                        viewModel.open(key)
                    }
                },
                onViewApplicationStatuses = {
                    if (claimExistingLandingAction()) statusViewModel.open(key)
                },
                onRateService = if (reviewViewModel != null && canOpenAuxiliary && landingIdle != null) {
                    { openAuxiliary(LandingDestination.REVIEW) }
                } else null,
                onCheckPropertyValue = if (canOpenAuxiliary && landingIdle != null) {
                    { openAuxiliary(LandingDestination.VALUATION) }
                } else null,
                onOpenSupport = if (supportAvailable && canOpenAuxiliary && landingIdle != null) {
                    { openAuxiliary(LandingDestination.SUPPORT) }
                } else null,
                modifier = modifier,
            )
        }
    } else {
        if (state.phase != LoanPhase.EDITING && showDiscardDialog) {
            showDiscardDialog = false
        }

        val reviewState = activePayslipFlow?.reviewState?.collectAsStateWithLifecycle()?.value
            ?: PayslipReviewState.Idle
        val payslipScanUiState = if (isEditingOwnDraft && activePayslipFlow != null) {
            when {
                reviewState is PayslipReviewState.Reading && reviewState.owner == key ->
                    PayslipScanUiState.Reading
                reviewState is PayslipReviewState.Failed && reviewState.owner == key ->
                    PayslipScanUiState.AnalysisFailed
                activePayslipFlow.cameraErrorOwner == key ->
                    PayslipScanUiState.CameraError
                else -> PayslipScanUiState.Idle
            }
        } else {
            PayslipScanUiState.Idle
        }

        val handleBack: () -> Unit = {
            when (state.phase) {
                LoanPhase.SENDING -> Unit
                LoanPhase.EDITING -> {
                    if (state.draft.hasUnsavedChanges()) {
                        showDiscardDialog = true
                    } else {
                        showDiscardDialog = false
                        activePayslipFlow?.abandon(key)
                        viewModel.close(key)
                    }
                }
                LoanPhase.RECEIPT,
                LoanPhase.UNCONFIRMED,
                LoanPhase.DENIED,
                -> {
                    showDiscardDialog = false
                    activePayslipFlow?.abandon(key)
                    viewModel.close(key)
                }
                else -> Unit
            }
        }

        BackHandler(enabled = true, onBack = handleBack)

        LoanApplicationScreen(
            state = state,
            onEdit = { field, text -> viewModel.edit(key, field, text) },
            onDebt = { yes -> viewModel.chooseDebt(key, yes) },
            onSubmit = {
                activePayslipFlow?.abandon(key)
                viewModel.submit(key)
            },
            onBack = handleBack,
            modifier = modifier,
            onScanPayslip = if (activePayslipFlow != null && isEditingOwnDraft) {
                { activePayslipFlow.startScan(key) }
            } else {
                null
            },
            payslipScanUiState = payslipScanUiState,
        )

        if (showDiscardDialog && state.phase == LoanPhase.EDITING) {
            AlertDialog(
                onDismissRequest = { showDiscardDialog = false },
                title = { Text(text = "Leave this application?") },
                text = { Text(text = "Your entries will be lost if you leave now.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showDiscardDialog = false
                            activePayslipFlow?.abandon(key)
                            viewModel.close(key)
                        },
                    ) {
                        Text(text = "Discard and leave")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { showDiscardDialog = false },
                    ) {
                        Text(text = "Keep editing")
                    }
                },
            )
        }

        if (
            !showDiscardDialog &&
            activePayslipFlow != null &&
            isEditingOwnDraft &&
            reviewState is PayslipReviewState.Ready &&
            reviewState.owner == key
        ) {
            val expectedReady = reviewState
            PayslipReviewDialog(
                result = expectedReady.result,
                onApplyEstimate = { amount ->
                    val latest = viewModel.state.value
                    val expectedEstimate = expectedReady.result.annualGrossEstimate
                        ?.takeIf { it.signum() > 0 }
                    if (
                        !showDiscardDialogState.value &&
                        latest.owner == key &&
                        latest.phase == LoanPhase.EDITING &&
                        expectedEstimate != null &&
                        amount == expectedEstimate
                    ) {
                        val consumed = activePayslipFlow.consumeReady(key, expectedReady)
                        val consumedEstimate = consumed?.annualGrossEstimate
                            ?.takeIf { it.signum() > 0 }
                        if (consumedEstimate != null) {
                            viewModel.edit(key, LoanField.INCOME, consumedEstimate.toPlainString())
                        }
                    }
                },
                onDismiss = {
                    if (!showDiscardDialogState.value) {
                        activePayslipFlow.consumeReady(key, expectedReady)
                    }
                },
            )
        }
    }
}

private class ActiveMessagingBridge(
    val sessionOwner: SessionOwner,
    val startViewModel: ConversationStartViewModel,
    val selectionViewModel: BorrowerConversationSelectionViewModel,
    val conversationBridge: ContactsConversationBridge,
)

@Composable
private fun ContactsOverlay(
    selection: ContactsSelection,
    lifecycleViewModel: BorrowerContactsLifecycleViewModel,
    authenticatedState: SessionState.Authenticated,
    currentOwner: SessionKey,
    isBorrower: Boolean,
    statusOpenOwner: () -> SessionKey?,
    statusState: () -> ApplicationStatusUiState,
    sessionOwner: SessionOwner? = null,
    startViewModel: ConversationStartViewModel? = null,
    selectionViewModel: BorrowerConversationSelectionViewModel? = null,
    conversationBridge: ContactsConversationBridge? = null,
    onConversationAuthorized: ((AuthorizedConversationSelection) -> Unit)? = null,
    viewModel: MessagingContactsViewModel = hiltViewModel(),
) {
    val gate = lifecycleViewModel.gate
    val rawState by viewModel.state.collectAsStateWithLifecycle()
    val activeBridge = if (
        sessionOwner != null &&
        startViewModel != null &&
        selectionViewModel != null &&
        conversationBridge != null &&
        onConversationAuthorized != null
    ) {
        ActiveMessagingBridge(
            sessionOwner = sessionOwner,
            startViewModel = startViewModel,
            selectionViewModel = selectionViewModel,
            conversationBridge = conversationBridge,
        )
    } else {
        null
    }

    val startState: ConversationStartUiState? = if (activeBridge != null) {
        activeBridge.startViewModel.state.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val selectionState: BorrowerConversationSelectionState? = if (activeBridge != null) {
        activeBridge.selectionViewModel.state.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val currentAuthenticatedState = rememberUpdatedState(authenticatedState)
    val currentStatusOpenOwner = rememberUpdatedState(statusOpenOwner)
    val currentStatusState = rememberUpdatedState(statusState)
    val currentOnConversationAuthorized = rememberUpdatedState(onConversationAuthorized)

    LaunchedEffect(lifecycleViewModel, viewModel, selection.token, startViewModel, selectionViewModel) {
        lifecycleViewModel.prepareSelection(
            selection = selection,
            contactsViewModel = viewModel,
            startViewModel = activeBridge?.startViewModel,
            selectionViewModel = activeBridge?.selectionViewModel,
        )
    }

    if (activeBridge != null && startState != null && selectionState != null) {
        LaunchedEffect(selection.token, startState.status) {
            if (startState.status is StartStatus.Confirmed) {
                activeBridge.conversationBridge.handleStartConfirmed(
                    selection = selection,
                    gate = gate,
                    authenticatedState = currentAuthenticatedState.value,
                    sessionOwner = activeBridge.sessionOwner,
                    statusOpenOwner = currentStatusOpenOwner.value(),
                    statusState = currentStatusState.value(),
                    contactsViewModel = viewModel,
                    startViewModel = activeBridge.startViewModel,
                    selectionViewModel = activeBridge.selectionViewModel,
                )
            }
        }

        LaunchedEffect(selection.token, selectionState) {
            if (selectionState is BorrowerConversationSelectionState.Authorized) {
                val consumer = currentOnConversationAuthorized.value ?: return@LaunchedEffect
                activeBridge.conversationBridge.handleAuthorized(
                    selection = selection,
                    gate = gate,
                    authenticatedState = currentAuthenticatedState.value,
                    sessionOwner = activeBridge.sessionOwner,
                    statusOpenOwner = currentStatusOpenOwner.value(),
                    statusState = currentStatusState.value(),
                    contactsState = viewModel.state.value,
                    selectionViewModel = activeBridge.selectionViewModel,
                    onConversationAuthorized = consumer,
                )
            }
        }
    }

    val closeOverlay: () -> Unit = {
        lifecycleViewModel.closeSelection(selection)
    }

    BackHandler(onBack = closeOverlay)

    val displayState = if (
        rawState.owner == selection.owner &&
        rawState.applicationId == selection.applicationId
    ) {
        rawState
    } else {
        MessagingContactsUiState(
            owner = selection.owner,
            applicationId = selection.applicationId,
            status = ContactsStatus.Loading,
        )
    }

    val scopedStartState = startState?.takeIf {
        it.key == selection.owner && it.appId == selection.applicationId
    }
    val isConversationActionBusy = activeBridge != null && (
        scopedStartState?.status == StartStatus.Starting ||
            scopedStartState?.status is StartStatus.Confirmed ||
            selectionState is BorrowerConversationSelectionState.Loading ||
            selectionState is BorrowerConversationSelectionState.Unconfirmed ||
            selectionState is BorrowerConversationSelectionState.Authorized ||
            activeBridge.conversationBridge.isDeliveredFor(selection.token)
        )
    val disabledConversationTypes = if (activeBridge != null && scopedStartState != null) {
        scopedStartState.unresolvedTypes
    } else {
        emptySet()
    }
    val conversationStatusMessage = if (
        activeBridge != null &&
        displayState.status is ContactsStatus.Available
    ) {
        when {
            scopedStartState?.status == StartStatus.Starting ||
                scopedStartState?.status is StartStatus.Confirmed ||
                selectionState is BorrowerConversationSelectionState.Loading ->
                stringResource(R.string.application_status_contacts_opening)
            selectionState is BorrowerConversationSelectionState.Denied ->
                stringResource(R.string.application_status_contacts_start_denied)
            selectionState is BorrowerConversationSelectionState.MetadataMismatch ->
                stringResource(R.string.application_status_contacts_verify_mismatch)
            selectionState is BorrowerConversationSelectionState.Unconfirmed ->
                stringResource(R.string.application_status_contacts_verify_unconfirmed)
            scopedStartState?.status == StartStatus.Unconfirmed ->
                stringResource(R.string.application_status_contacts_start_unconfirmed)
            scopedStartState?.status is StartStatus.Denied ->
                stringResource(R.string.application_status_contacts_start_denied)
            scopedStartState?.status is StartStatus.Rejected ||
                scopedStartState?.status == StartStatus.InvalidApplicationId ->
                stringResource(R.string.application_status_contacts_start_unavailable)
            scopedStartState?.status == StartStatus.TokenUnavailable ->
                stringResource(R.string.application_status_contacts_start_retry_later)
            scopedStartState != null && scopedStartState.unresolvedTypes.isNotEmpty() ->
                stringResource(R.string.application_status_contacts_start_unconfirmed)
            else -> null
        }
    } else {
        null
    }
    val onSelectConversation: ((ConversationType) -> Unit)? = if (activeBridge != null) {
        { chosenType ->
            activeBridge.conversationBridge.startConversation(
                selection = selection,
                chosenType = chosenType,
                gate = gate,
                authenticatedState = currentAuthenticatedState.value,
                sessionOwner = activeBridge.sessionOwner,
                statusOpenOwner = currentStatusOpenOwner.value(),
                statusState = currentStatusState.value(),
                contactsState = viewModel.state.value,
                startViewModel = activeBridge.startViewModel,
                selectionViewModel = activeBridge.selectionViewModel,
            )
        }
    } else {
        null
    }
    val onRetryConversationVerification: (() -> Unit)? = if (
        activeBridge != null &&
        selectionState == BorrowerConversationSelectionState.Unconfirmed
    ) {
        {
            activeBridge.conversationBridge.retryVerification(
                selection = selection,
                gate = gate,
                authenticatedState = currentAuthenticatedState.value,
                sessionOwner = activeBridge.sessionOwner,
                statusOpenOwner = currentStatusOpenOwner.value(),
                statusState = currentStatusState.value(),
                contactsViewModel = viewModel,
                selectionViewModel = activeBridge.selectionViewModel,
            )
        }
    } else {
        null
    }

    Dialog(onDismissRequest = closeOverlay) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                MessagingContactsPane(
                    state = displayState,
                    onRetry = {
                        gate.retry(
                            selection = selection,
                            currentOwner = currentOwner,
                            isBorrower = isBorrower,
                            statusOpenOwner = statusOpenOwner(),
                        ) { owner, applicationId ->
                            viewModel.retry(owner, applicationId)
                        }
                    },
                    onSelectConversation = onSelectConversation,
                    isConversationActionBusy = isConversationActionBusy,
                    disabledConversationTypes = disabledConversationTypes,
                    conversationStatusMessage = conversationStatusMessage,
                    onRetryConversationVerification = onRetryConversationVerification,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = closeOverlay,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.application_status_contacts_close))
                    }
                }
            }
        }
    }
}
