package com.mortgee.al_mobile.ui.messaging

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ConversationMessagePageDto
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.repository.ConversationReadRepository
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

data class HistoryOwner(val key: SessionKey, val conversationId: String)

sealed interface ConversationHistoryUiState {
    data object Initial : ConversationHistoryUiState
    data class Loading(val owner: HistoryOwner, val previous: ConversationMessagePageDto?) : ConversationHistoryUiState
    data class Failed(val owner: HistoryOwner, val previous: ConversationMessagePageDto?) : ConversationHistoryUiState
    data class Empty(val owner: HistoryOwner, val nextCursor: String?) : ConversationHistoryUiState

    /** Raw server fields and newest-first order, including the opaque cursor for older pages. */
    data class Loaded(val owner: HistoryOwner, val page: ConversationMessagePageDto) : ConversationHistoryUiState
}

internal fun SessionState.activeBorrowerKey(): SessionKey? {
    val authenticated = this as? SessionState.Authenticated ?: return null
    if (authenticated.role != BackendRole.BORROWER) return null
    if (authenticated.key.uid.isBlank() || authenticated.uid != authenticated.key.uid) return null
    if (authenticated.key.generation <= 0L) return null
    return authenticated.key
}

@HiltViewModel
class ConversationHistoryViewModel internal constructor(
    private val sessions: StateFlow<SessionState>?,
    private val fetch: suspend (SessionKey, String, Int?, String?) -> Result<ConversationMessagePageDto>,
) : ViewModel() {
    @Inject
    constructor(
        repository: ConversationReadRepository,
        sessionOwner: SessionOwner,
    ) : this(sessionOwner.sessionState, repository::getMessages)

    internal constructor(
        fetch: suspend (SessionKey, String, Int?, String?) -> Result<ConversationMessagePageDto>,
    ) : this(null, fetch)

    private val _state = MutableStateFlow<ConversationHistoryUiState>(ConversationHistoryUiState.Initial)
    val state: StateFlow<ConversationHistoryUiState> = _state.asStateFlow()

    private var observedBorrowerKey: SessionKey? = sessions?.value?.activeBorrowerKey()
    private var owner: HistoryOwner? = null
    private var page: ConversationMessagePageDto? = null
    private var request: Job? = null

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
        owner: HistoryOwner?,
        uiState: ConversationHistoryUiState = state.value,
    ): Boolean {
        if (owner == null || owner.conversationId.isBlank()) return false
        if (!isTrusted(owner.key)) return false
        val stateOwner = when (uiState) {
            ConversationHistoryUiState.Initial -> null
            is ConversationHistoryUiState.Loading -> uiState.owner
            is ConversationHistoryUiState.Failed -> uiState.owner
            is ConversationHistoryUiState.Empty -> uiState.owner
            is ConversationHistoryUiState.Loaded -> uiState.owner
        }
        return stateOwner == owner
    }

    /** Call on each session or conversation change, including null on sign-out or close. */
    @MainThread
    fun open(key: SessionKey?, conversationId: String?) {
        sessions?.let { syncSession(it.value) }
        val session = key?.takeIf { it.uid.isNotBlank() && it.generation > 0L }
        if (sessions != null && key != null && !isTrusted(session)) return
        val next = if (session == null || conversationId.isNullOrBlank()) null else HistoryOwner(session, conversationId)
        if (next == owner) return

        val old = request
        request = null
        owner = next
        page = null
        _state.value = ConversationHistoryUiState.Initial
        old?.cancel()
        if (next != null) refresh()
    }

    @MainThread
    fun refresh() {
        sessions?.let { syncSession(it.value) }
        val captured = owner ?: return
        if (!isTrusted(captured.key)) return
        if (request != null) return

        // Install the job before Main.immediate can run even a synchronous fetch to completion.
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                fetch(captured.key, captured.conversationId, null, null)
            } catch (error: Exception) {
                Result.failure(error)
            }
            // Job identity also distinguishes a close and reopen of the very same conversation.
            if (request !== coroutineContext[Job] || owner != captured || !isActive) return@launch
            if (!isTrusted(captured.key)) {
                sessions?.let { syncSession(it.value) }
                return@launch
            }
            request = null

            when (val error = result.exceptionOrNull()) {
                is PrivateTokenException.StaleSession, is PrivateTokenException.NoActiveSession -> open(null, null)
                null -> {
                    val latest = result.getOrThrow()
                    val snapshot = latest.copy(messages = latest.messages.distinctBy { it.messageId })
                    page = snapshot
                    _state.value = if (snapshot.messages.isEmpty()) {
                        ConversationHistoryUiState.Empty(captured, snapshot.nextCursor)
                    } else {
                        ConversationHistoryUiState.Loaded(captured, snapshot)
                    }
                }
                else -> {
                    _state.value = ConversationHistoryUiState.Failed(captured, page)
                    if (error is CancellationException) throw error
                }
            }
        }
        request = job
        _state.value = ConversationHistoryUiState.Loading(captured, page)
        job.start()
    }

    private fun isTrusted(key: SessionKey?): Boolean {
        if (key == null || key.uid.isBlank() || key.generation <= 0L) return false
        val liveSessions = sessions ?: return true
        return liveSessions.value.activeBorrowerKey() == key
    }

    private fun syncSession(latest: SessionState) {
        val liveBorrowerKey = latest.activeBorrowerKey()
        val sessionChanged = liveBorrowerKey != observedBorrowerKey
        val ownerMismatch = owner != null && owner?.key != liveBorrowerKey
        if (!sessionChanged && !ownerMismatch) return

        observedBorrowerKey = liveBorrowerKey
        if (ownerMismatch) {
            clearOwner()
        }
    }

    private fun clearOwner() {
        val old = request
        request = null
        owner = null
        page = null
        _state.value = ConversationHistoryUiState.Initial
        old?.cancel()
    }
}
