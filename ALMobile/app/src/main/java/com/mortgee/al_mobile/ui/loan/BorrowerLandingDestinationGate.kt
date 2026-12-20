package com.mortgee.al_mobile.ui.loan

import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class LandingDestination {
    REVIEW,
    VALUATION,
    SUPPORT,
}

internal sealed interface LandingDestinationState {
    data class Idle(
        val landingToken: Long,
        private val identity: Any = Any(),
    ) : LandingDestinationState

    data class Open(
        val owner: SessionKey,
        val destination: LandingDestination,
        val openingToken: Long,
        private val identity: Any = Any(),
    ) : LandingDestinationState
}

/**
 * Main-thread gate coordinating mutually exclusive borrower landing destinations
 * and existing loan/status actions through a single StateFlow snapshot.
 */
internal class BorrowerLandingDestinationGate(
    val expectedOwner: SessionKey,
) {
    private var nextLandingToken: Long = 1L
    private var nextOpeningToken: Long = 0L
    private var discarded: Boolean = false

    private val _state = MutableStateFlow<LandingDestinationState>(
        LandingDestinationState.Idle(landingToken = nextLandingToken),
    )
    val state: StateFlow<LandingDestinationState> = _state.asStateFlow()

    val isDiscarded: Boolean
        get() = discarded

    fun isCurrentIdle(
        expectedIdle: LandingDestinationState.Idle,
        capturedOwner: SessionKey,
    ): Boolean {
        if (discarded) return false
        if (capturedOwner != expectedOwner) return false
        val currentIdle = _state.value as? LandingDestinationState.Idle ?: return false
        return currentIdle === expectedIdle
    }

    fun claimIdleForExistingAction(
        expectedIdle: LandingDestinationState.Idle,
        capturedOwner: SessionKey,
        isLoanFormOpen: Boolean = false,
        isStatusOpen: Boolean = false,
    ): Boolean {
        if (!isCurrentIdle(expectedIdle = expectedIdle, capturedOwner = capturedOwner)) {
            return false
        }
        if (isLoanFormOpen || isStatusOpen) return false
        _state.value = nextIdle()
        return true
    }

    fun activeIfEligible(
        authenticatedState: SessionState.Authenticated,
        liveSessionState: SessionState?,
        hasLiveSessionOwner: Boolean,
        isLoanFormOpen: Boolean,
        isStatusOpen: Boolean,
        current: LandingDestinationState? = _state.value,
    ): LandingDestinationState.Open? {
        if (discarded) return null
        val currentOpen = current as? LandingDestinationState.Open ?: return null
        val liveOpen = _state.value as? LandingDestinationState.Open ?: return null
        if (currentOpen !== liveOpen) return null
        if (currentOpen.owner != expectedOwner) return null
        if (isLoanFormOpen || isStatusOpen) return null
        if (!canAuthorize(expectedOwner, authenticatedState, liveSessionState, hasLiveSessionOwner)) {
            return null
        }
        return currentOpen
    }

    fun tryOpen(
        expectedIdle: LandingDestinationState.Idle,
        capturedOwner: SessionKey,
        destination: LandingDestination,
        authenticatedState: SessionState.Authenticated,
        liveSessionState: SessionState?,
        hasLiveSessionOwner: Boolean,
        isLoanFormOpen: Boolean,
        isStatusOpen: Boolean,
    ): LandingDestinationState.Open? {
        if (!isCurrentIdle(expectedIdle = expectedIdle, capturedOwner = capturedOwner)) {
            return null
        }
        if (isLoanFormOpen || isStatusOpen) return null
        if (!canAuthorize(expectedOwner, authenticatedState, liveSessionState, hasLiveSessionOwner)) {
            return null
        }
        nextOpeningToken += 1L
        val opened = LandingDestinationState.Open(
            owner = expectedOwner,
            destination = destination,
            openingToken = nextOpeningToken,
        )
        _state.value = opened
        return opened
    }

    fun close(open: LandingDestinationState.Open): Boolean {
        if (discarded) return false
        val current = _state.value as? LandingDestinationState.Open ?: return false
        if (current !== open) return false
        if (current.owner != expectedOwner || open.owner != expectedOwner) return false
        if (current.destination != open.destination || current.openingToken != open.openingToken) {
            return false
        }
        _state.value = nextIdle()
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
        val current = _state.value as? LandingDestinationState.Open ?: return false
        val stillEligible = activeIfEligible(
            authenticatedState = authenticatedState,
            liveSessionState = liveSessionState,
            hasLiveSessionOwner = hasLiveSessionOwner,
            isLoanFormOpen = isLoanFormOpen,
            isStatusOpen = isStatusOpen,
            current = current,
        ) != null
        if (!stillEligible) {
            _state.value = nextIdle()
            return true
        }
        return false
    }

    fun discard() {
        if (discarded) return
        discarded = true
        _state.value = nextIdle()
    }

    private fun nextIdle(): LandingDestinationState.Idle {
        nextLandingToken += 1L
        return LandingDestinationState.Idle(landingToken = nextLandingToken)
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
