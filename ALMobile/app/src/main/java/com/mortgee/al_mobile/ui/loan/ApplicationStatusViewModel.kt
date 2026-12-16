package com.mortgee.al_mobile.ui.loan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.repository.ApplicationStatusRepository
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ApplicationStatusUiState {
    val owner: SessionKey?

    data object Idle : ApplicationStatusUiState {
        override val owner: SessionKey? = null
    }

    data class Loading(override val owner: SessionKey) : ApplicationStatusUiState
    data class Loaded(
        override val owner: SessionKey,
        val rows: List<ApplicationStatusDto>,
    ) : ApplicationStatusUiState
    data class Failed(override val owner: SessionKey) : ApplicationStatusUiState
}

@HiltViewModel
class ApplicationStatusViewModel internal constructor(
    private val fetch: suspend (SessionKey) -> Result<List<ApplicationStatusDto>>,
    private val sessions: StateFlow<SessionState>,
) : ViewModel() {

    @Inject
    constructor(
        repo: ApplicationStatusRepository,
        owner: SessionOwner,
    ) : this(repo::list, owner.sessionState)

    private val _openOwner = MutableStateFlow<SessionKey?>(null)
    val openOwner: StateFlow<SessionKey?> = _openOwner.asStateFlow()

    private val _state = MutableStateFlow<ApplicationStatusUiState>(ApplicationStatusUiState.Idle)
    val state: StateFlow<ApplicationStatusUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            sessions.collect {
                val screenOwner = _openOwner.value
                if (screenOwner != null && !isCurrent(screenOwner)) {
                    _openOwner.value = null
                }
                val owner = _state.value.owner
                if (owner != null && !isCurrent(owner)) {
                    _state.value = ApplicationStatusUiState.Idle
                }
            }
        }
    }

    private fun isCurrent(key: SessionKey): Boolean {
        val current = sessions.value as? SessionState.Authenticated ?: return false
        return current.role == BackendRole.BORROWER && current.key == key
    }

    fun open(key: SessionKey) {
        if (!isCurrent(key) || _openOwner.value == key) return
        _openOwner.value = key
        load(key)
    }

    fun close(key: SessionKey) {
        if (_openOwner.value != key) return
        _openOwner.value = null
        _state.value = ApplicationStatusUiState.Idle
    }

    fun load(key: SessionKey) {
        val loading = ApplicationStatusUiState.Loading(key)
        if (!isCurrent(key) || _state.value == loading) return

        _state.value = loading
        viewModelScope.launch {
            if (_state.value !== loading || !isCurrent(key)) return@launch
            val rows = try {
                fetch(key).getOrThrow()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (_state.value === loading && isCurrent(key)) {
                _state.value = if (rows == null) {
                    ApplicationStatusUiState.Failed(key)
                } else {
                    ApplicationStatusUiState.Loaded(key, rows)
                }
            }
        }
    }
}
