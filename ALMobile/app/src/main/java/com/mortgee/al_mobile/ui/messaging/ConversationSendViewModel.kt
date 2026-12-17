package com.mortgee.al_mobile.ui.messaging

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.data.repository.ConversationSendOutcome
import com.mortgee.al_mobile.data.repository.ConversationSendRepository
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SendOwner(val key: SessionKey, val conversationId: String)

/**
 * In-memory, process-local receipt for a server-confirmed send awaiting post-confirmed history refresh.
 * Never persisted in SavedState.
 */
data class ConfirmedSendReceipt(
    val owner: SendOwner,
    val messageId: String,
) {
    override fun toString() = "ConfirmedSendReceipt(redacted)"
}

sealed interface SendStatus {
    data object Idle : SendStatus
    data object InvalidDraft : SendStatus
    data object Sending : SendStatus
    data object TokenUnavailable : SendStatus
    data class Denied(val code: Int) : SendStatus
    data class Rejected(val code: Int) : SendStatus
    data class Confirmed(val messageId: String) : SendStatus

    /** History can be refreshed independently. No history page proves this attempt succeeded. */
    data object Unconfirmed : SendStatus
}

data class ConversationSendUiState(
    val owner: SendOwner? = null,
    val draft: String = "",
    val status: SendStatus = SendStatus.Idle,
) {
    override fun toString() = "ConversationSendUiState(status=${status.javaClass.simpleName})"
}

/**
 * Scope this holder above individual conversation screens and deliver actual session changes
 * to [open] even while closed. Duplicate protection ends on disposal or session change and
 * does not survive process death.
 */
@HiltViewModel
class ConversationSendViewModel internal constructor(
    private val sessions: StateFlow<SessionState>?,
    private val submit: suspend (SessionKey, String, String) -> ConversationSendOutcome,
) : ViewModel() {
    @Inject
    constructor(
        repository: ConversationSendRepository,
        sessionOwner: SessionOwner,
    ) : this(sessionOwner.sessionState, repository::send)

    internal constructor(
        submit: suspend (SessionKey, String, String) -> ConversationSendOutcome,
    ) : this(null, submit)

    private val _state = MutableStateFlow(ConversationSendUiState())
    val state: StateFlow<ConversationSendUiState> = _state.asStateFlow()

    private val _pendingConfirmedReceipt = MutableStateFlow<ConfirmedSendReceipt?>(null)
    val pendingConfirmedReceipt: StateFlow<ConfirmedSendReceipt?> = _pendingConfirmedReceipt.asStateFlow()

    private var observedBorrowerKey: SessionKey? = sessions?.value?.activeBorrowerKey()
    private var request: Job? = null
    private var revision = 0L

    private var activeKey: SessionKey? = null
    private val unresolvedIds = mutableSetOf<String>()

    init {
        if (sessions != null) {
            viewModelScope.launch {
                sessions.collect { latest ->
                    syncSession(latest)
                }
            }
        }
    }

    /** Synchronous ownership check against live session state to deny stale renders before observer runs. */
    fun owns(
        owner: SendOwner?,
        uiState: ConversationSendUiState = state.value,
    ): Boolean {
        if (owner == null || owner.conversationId.isBlank()) return false
        if (!isTrusted(owner.key)) return false
        return uiState.owner == owner
    }

    /** Pass the active key with a null conversation on close. Pass a null key on sign-out. */
    @MainThread
    fun open(key: SessionKey?, conversationId: String?) {
        sessions?.let { syncSession(it.value) }
        val session = key?.takeIf { it.uid.isNotBlank() && it.generation > 0L }
        if (sessions != null && key != null && !isTrusted(session)) return
        if (session != activeKey) {
            unresolvedIds.clear()
            _pendingConfirmedReceipt.value = null
            activeKey = session
        }
        val next = if (session == null || conversationId.isNullOrBlank()) {
            null
        } else {
            SendOwner(session, conversationId)
        }
        val current = state.value
        val previous = current.owner
        if (next == previous) return

        // Dispatch is opaque, so even a scheduled send may have reached the server.
        if (previous != null && previous.key == session &&
            (current.status == SendStatus.Sending || current.status == SendStatus.Unconfirmed)
        ) {
            unresolvedIds.add(previous.conversationId)
        }

        val old = request
        request = null
        revision = 0
        _pendingConfirmedReceipt.value = null
        val status = if (next != null && next.conversationId in unresolvedIds) {
            SendStatus.Unconfirmed
        } else {
            SendStatus.Idle
        }
        _state.value = ConversationSendUiState(next, status = status)
        old?.cancel()
    }

    @MainThread
    fun updateDraft(text: String) {
        sessions?.let { syncSession(it.value) }
        val current = state.value
        val owner = current.owner ?: return
        if (!isTrusted(owner.key) || current.draft == text) return
        revision++
        val status = when (current.status) {
            SendStatus.Sending, SendStatus.Unconfirmed -> current.status
            else -> SendStatus.Idle
        }
        _state.value = current.copy(draft = text, status = status)
    }

    @MainThread
    fun send() {
        sessions?.let { syncSession(it.value) }
        val snapshot = state.value
        val owner = snapshot.owner ?: return
        if (!isTrusted(owner.key)) return
        if (request != null || snapshot.status == SendStatus.Unconfirmed) return
        if (_pendingConfirmedReceipt.value != null) return
        // Match ConversationSendApi before dispatch. Python strip also recognizes NEL.
        val raw = snapshot.draft
        if (raw.codePointCount(0, raw.length) !in 1..2000 || raw.all { it.isWhitespace() || it == '\u0085' }) {
            _state.value = snapshot.copy(status = SendStatus.InvalidDraft)
            return
        }

        val sentRevision = revision
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            // The repository doesn't expose its internal dispatch point.
            val outcome = try {
                submit(owner.key, owner.conversationId, raw)
            } catch (cancelled: CancellationException) {
                finish(owner, sentRevision, ConversationSendOutcome.Unconfirmed)
                throw cancelled
            } catch (_: Exception) {
                ConversationSendOutcome.Unconfirmed
            }
            finish(owner, sentRevision, if (isActive) outcome else ConversationSendOutcome.Unconfirmed)
        }
        // Lock before publishing or starting, even on Main.immediate.
        request = job
        _state.value = snapshot.copy(status = SendStatus.Sending)
        job.start()
    }

    /**
     * Acknowledges an exact matching pending confirmed receipt once the post-confirmed
     * history GET has been accepted. Stale or mismatched receipts are ignored.
     */
    @MainThread
    fun acknowledgeConfirmedReceipt(receipt: ConfirmedSendReceipt): Boolean {
        sessions?.let { syncSession(it.value) }
        val currentOwner = state.value.owner ?: return false
        if (!isTrusted(currentOwner.key)) return false
        if (receipt.owner != currentOwner || receipt.messageId.isBlank()) return false
        val currentReceipt = _pendingConfirmedReceipt.value ?: return false
        if (currentReceipt != receipt) return false
        _pendingConfirmedReceipt.value = null
        return true
    }

    private suspend fun finish(owner: SendOwner, sentRevision: Long, outcome: ConversationSendOutcome) {
        val current = state.value
        // A non-cooperative return may even belong to an earlier opening of this same owner.
        if (request !== kotlin.coroutines.coroutineContext[Job] || current.owner != owner) return
        if (!isTrusted(owner.key)) {
            sessions?.let { syncSession(it.value) }
            return
        }
        request = null
        var confirmedReceipt: ConfirmedSendReceipt? = null
        val status = when (outcome) {
            ConversationSendOutcome.NoActiveSession, ConversationSendOutcome.StaleSession -> return open(null, null)
            ConversationSendOutcome.TokenUnavailable -> SendStatus.TokenUnavailable
            is ConversationSendOutcome.Denied -> SendStatus.Denied(outcome.code)
            is ConversationSendOutcome.Rejected -> SendStatus.Rejected(outcome.code)
            ConversationSendOutcome.Unconfirmed -> SendStatus.Unconfirmed
            is ConversationSendOutcome.Confirmed -> {
                if (outcome.conversationId == owner.conversationId && outcome.senderId == owner.key.uid &&
                    outcome.messageId.isNotBlank()
                ) {
                    confirmedReceipt = ConfirmedSendReceipt(owner = owner, messageId = outcome.messageId)
                    SendStatus.Confirmed(outcome.messageId)
                } else {
                    SendStatus.Unconfirmed
                }
            }
        }
        if (confirmedReceipt != null) {
            _pendingConfirmedReceipt.value = confirmedReceipt
        }
        val clear = status is SendStatus.Confirmed && revision == sentRevision
        _state.value = current.copy(draft = if (clear) "" else current.draft, status = status)
    }

    private fun isTrusted(key: SessionKey?): Boolean {
        if (key == null || key.uid.isBlank() || key.generation <= 0L) return false
        val liveSessions = sessions ?: return true
        return liveSessions.value.activeBorrowerKey() == key
    }

    private fun syncSession(latest: SessionState) {
        val liveBorrowerKey = latest.activeBorrowerKey()
        val currentOwner = _state.value.owner
        val sessionChanged = liveBorrowerKey != observedBorrowerKey
        val activeKeyMismatch = activeKey != null && activeKey != liveBorrowerKey
        val ownerMismatch = currentOwner != null && currentOwner.key != liveBorrowerKey
        val receiptMismatch = _pendingConfirmedReceipt.value?.let { it.owner.key != liveBorrowerKey } == true
        if (!sessionChanged && !activeKeyMismatch && !ownerMismatch && !receiptMismatch) return

        observedBorrowerKey = liveBorrowerKey
        if (activeKeyMismatch || sessionChanged || receiptMismatch) {
            unresolvedIds.clear()
            _pendingConfirmedReceipt.value = null
            activeKey = liveBorrowerKey
        }
        if (ownerMismatch) {
            val old = request
            request = null
            revision = 0
            _pendingConfirmedReceipt.value = null
            _state.value = ConversationSendUiState()
            old?.cancel()
        }
    }
}
