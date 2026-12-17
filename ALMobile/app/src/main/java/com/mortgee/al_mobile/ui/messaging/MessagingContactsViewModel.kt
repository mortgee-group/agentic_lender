package com.mortgee.al_mobile.ui.messaging

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.model.MessagingContactDto
import com.mortgee.al_mobile.data.repository.MessagingContactsRepository
import com.mortgee.al_mobile.data.repository.MessagingContactsResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ContactsStatus {
    data object Idle : ContactsStatus
    data object Loading : ContactsStatus
    data class Available(val contacts: List<MessagingContactDto>) : ContactsStatus
    data object Empty : ContactsStatus
    data object Unsupported : ContactsStatus
    data object Unavailable : ContactsStatus
    data object SignInRequired : ContactsStatus
    data object Stale : ContactsStatus
    data object TransientFailure : ContactsStatus
}

data class MessagingContactsUiState(
    val owner: SessionKey? = null,
    val applicationId: String? = null,
    val status: ContactsStatus = ContactsStatus.Idle,
) {
    val canRetry: Boolean get() = status == ContactsStatus.TransientFailure
}

@HiltViewModel
class MessagingContactsViewModel internal constructor(
    private val repository: MessagingContactsRepository,
    private val sessions: StateFlow<SessionState>,
) : ViewModel() {
    @Inject
    constructor(repository: MessagingContactsRepository, owner: SessionOwner) :
        this(repository, owner.sessionState)

    private val _state = MutableStateFlow(MessagingContactsUiState())
    val state: StateFlow<MessagingContactsUiState> = _state.asStateFlow()
    private var request: Job? = null

    init {
        viewModelScope.launch {
            sessions.collect {
                val owner = _state.value.owner ?: return@collect
                if (!isCurrent(owner)) clear(sessionStatus())
            }
        }
    }

    private fun isCurrent(key: SessionKey): Boolean {
        val session = sessions.value as? SessionState.Authenticated ?: return false
        return session.key == key && session.role == BackendRole.BORROWER
    }

    private fun sessionStatus() = if (sessions.value is SessionState.Authenticated) {
        ContactsStatus.Stale
    } else {
        ContactsStatus.SignInRequired
    }

    fun open(key: SessionKey, applicationId: String) {
        val current = _state.value
        if (!isCurrent(key)) {
            if (current.owner == null || !isCurrent(current.owner)) clear(sessionStatus())
            return
        }
        if (current.owner == key && current.applicationId == applicationId) return
        load(key, applicationId)
    }

    fun retry(key: SessionKey, applicationId: String) {
        val current = _state.value
        if (current.canRetry && current.owner == key && current.applicationId == applicationId && isCurrent(key)) {
            load(key, applicationId)
        }
    }

    fun close(key: SessionKey, applicationId: String) {
        val current = _state.value
        if (current.owner == key && current.applicationId == applicationId) clear(ContactsStatus.Idle)
    }

    private fun clear(status: ContactsStatus) {
        request?.cancel()
        request = null
        _state.value = MessagingContactsUiState(status = status)
    }

    private fun load(key: SessionKey, applicationId: String) {
        request?.cancel()
        val loading = MessagingContactsUiState(key, applicationId, ContactsStatus.Loading)
        _state.value = loading
        request = viewModelScope.launch {
            if (!isCurrent(key)) return@launch
            val result = repository.contacts(key, applicationId)
            ensureActive()
            if (_state.value !== loading || !isCurrent(key)) return@launch
            _state.value = loading.copy(status = result.toStatus(applicationId))
        }
    }
}

private fun MessagingContactsResult.toStatus(applicationId: String): ContactsStatus = when (this) {
    MessagingContactsResult.SignInRequired -> ContactsStatus.SignInRequired
    MessagingContactsResult.Stale -> ContactsStatus.Stale
    MessagingContactsResult.Unavailable -> ContactsStatus.Unavailable
    MessagingContactsResult.TransientFailure -> ContactsStatus.TransientFailure
    is MessagingContactsResult.Loaded -> when {
        data.applicationId != applicationId -> ContactsStatus.Unavailable
        data.contacts.isEmpty() -> ContactsStatus.Empty
        else -> {
            val known = data.contacts.filter {
                (it.role == "broker" && it.conversationType == "BROKER") ||
                    (it.role == "underwriter" && it.conversationType == "UNDERWRITER")
            }
            if (known.isEmpty()) ContactsStatus.Unsupported else ContactsStatus.Available(known)
        }
    }
}
