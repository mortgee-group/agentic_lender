package com.mortgee.al_mobile.ui.support

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.data.network.SupportRequestCreateDto
import com.mortgee.al_mobile.data.repository.SupportFeedbackRepository
import com.mortgee.al_mobile.data.repository.SupportSubmitResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.messaging.activeBorrowerKey
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class SupportBack { Stay, ConfirmDiscard, Leave }

@HiltViewModel
internal class SupportViewModel internal constructor(
    private val sessions: StateFlow<SessionState>,
    send: suspend (SessionKey, SupportRequestCreateDto) -> SupportSubmitResult,
) : ViewModel() {
    @Inject
    constructor(owner: SessionOwner, repository: SupportFeedbackRepository) :
        this(owner.sessionState, repository::submit)

    private val controller = SupportSubmitController(sessions, viewModelScope) { key, request ->
        if (sessions.value.activeBorrowerKey() == key) send(key, request) else SupportSubmitResult.Stale
    }
    val state = controller.state
    private val opened = MutableStateFlow<SessionKey?>(null)
    val openOwner = opened.asStateFlow()

    init {
        viewModelScope.launch {
            sessions.collect {
                if (opened.value != sessions.value.activeBorrowerKey()) opened.value = null
            }
        }
    }

    fun open(key: SessionKey) {
        if (owns(key, state.value)) opened.value = key
    }

    fun close(key: SessionKey) {
        if (back(key, state.value) == SupportBack.Leave) opened.compareAndSet(key, null)
    }

    fun owns(key: SessionKey, draft: SupportDraft): Boolean =
        draft.owner == key && state.value === draft && sessions.value.activeBorrowerKey() == key

    fun edit(key: SessionKey, draft: SupportDraft, subject: String, message: String) {
        if (owns(key, draft)) controller.edit(draft, subject, message)
    }

    fun submit(key: SessionKey, draft: SupportDraft) {
        if (owns(key, draft)) controller.submit(draft)
    }

    fun back(key: SessionKey, draft: SupportDraft): SupportBack = when {
        !owns(key, draft) || draft.status == SupportStatus.Sending -> SupportBack.Stay
        draft.status == SupportStatus.Unknown -> SupportBack.Leave
        draft.dirty -> SupportBack.ConfirmDiscard
        else -> SupportBack.Leave
    }

    fun discard(key: SessionKey, snapshot: SupportDraft): Boolean {
        if (back(key, snapshot) != SupportBack.ConfirmDiscard) return false
        controller.discard(snapshot)
        val cleared = state.value
        return owns(key, cleared) && !cleared.dirty && cleared.status == SupportStatus.Editing
    }
}
