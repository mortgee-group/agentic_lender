package com.mortgee.al_mobile.ui.loan

import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ActivePropertyValuation(
    val owner: SessionKey,
    val token: Long,
)

internal class PropertyValuationHostGate(
    val expectedOwner: SessionKey,
) {
    private val _activeSession = MutableStateFlow<ActivePropertyValuation?>(null)
    val activeSession: StateFlow<ActivePropertyValuation?> = _activeSession.asStateFlow()

    private var nextToken: Long = 0L
    private var discarded: Boolean = false

    val isDiscarded: Boolean
        get() = discarded

    fun activeIfEligible(
        authenticatedState: SessionState.Authenticated,
        liveSessionState: SessionState?,
        hasLiveSessionOwner: Boolean,
        isLoanFormOpen: Boolean,
        isStatusOpen: Boolean,
        current: ActivePropertyValuation? = _activeSession.value,
    ): ActivePropertyValuation? {
        if (discarded || current == null || current.owner != expectedOwner || current != _activeSession.value) return null
        if (isLoanFormOpen || isStatusOpen) return null
        if (!canAuthorize(expectedOwner, authenticatedState, liveSessionState, hasLiveSessionOwner)) {
            return null
        }
        return current
    }

    fun tryOpen(
        capturedOwner: SessionKey,
        authenticatedState: SessionState.Authenticated,
        liveSessionState: SessionState?,
        hasLiveSessionOwner: Boolean,
        isLoanFormOpen: Boolean,
        isStatusOpen: Boolean,
    ): ActivePropertyValuation? {
        if (discarded) return null
        if (capturedOwner != expectedOwner) return null
        if (_activeSession.value != null) return null
        if (isLoanFormOpen || isStatusOpen) return null
        if (!canAuthorize(expectedOwner, authenticatedState, liveSessionState, hasLiveSessionOwner)) {
            return null
        }
        nextToken += 1L
        val opened = ActivePropertyValuation(owner = expectedOwner, token = nextToken)
        _activeSession.value = opened
        return opened
    }

    fun close(
        owner: SessionKey,
        token: Long,
    ): Boolean {
        if (discarded) return false
        val current = _activeSession.value ?: return false
        if (owner != expectedOwner || current.owner != owner || current.token != token) {
            return false
        }
        _activeSession.value = null
        return true
    }

    fun reconcile(
        authenticatedState: SessionState.Authenticated,
        liveSessionState: SessionState?,
        hasLiveSessionOwner: Boolean,
        isLoanFormOpen: Boolean,
        isStatusOpen: Boolean,
    ): Boolean {
        if (discarded) return false
        val current = _activeSession.value ?: return false
        val stillEligible = activeIfEligible(
            authenticatedState = authenticatedState,
            liveSessionState = liveSessionState,
            hasLiveSessionOwner = hasLiveSessionOwner,
            isLoanFormOpen = isLoanFormOpen,
            isStatusOpen = isStatusOpen,
            current = current,
        ) != null
        if (!stillEligible) {
            _activeSession.value = null
            return true
        }
        return false
    }

    fun discard() {
        discarded = true
        _activeSession.value = null
    }

    companion object {
        fun canAuthorize(
            expectedOwner: SessionKey,
            authenticatedState: SessionState.Authenticated,
            liveSessionState: SessionState?,
            hasLiveSessionOwner: Boolean,
        ): Boolean {
            if (!hasLiveSessionOwner) return false
            if (authenticatedState.activeBorrowerKey() != expectedOwner) return false
            return liveSessionState?.activeBorrowerKey() == expectedOwner
        }
    }
}
