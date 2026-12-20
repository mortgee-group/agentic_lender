package com.mortgee.al_mobile.ui.note

import androidx.annotation.MainThread
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.repository.MortgageNoteStatus
import com.mortgee.al_mobile.data.repository.TokenizationReadOutcome
import com.mortgee.al_mobile.data.repository.TokenizationReadScope
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Object identity differentiates a reopened application from an old callback. */
internal class TokenizationNoteSelection(val scope: TokenizationReadScope)

internal data class TokenizationNoteState(
    val selection: TokenizationNoteSelection? = null,
    val loading: Boolean = false,
    val status: MortgageNoteStatus? = null,
)

/** Main-thread-only, read-only owner. The route supplies an authorization predicate
 * tied to the current borrower-owned application selection and its generation.
 * No polling, persistence, transaction initiation or blockchain verification. */
internal class TokenizationNoteOwner(
    private val sessions: StateFlow<SessionState>,
    private val coroutineScope: CoroutineScope,
    private val read: suspend (
        TokenizationReadScope, (TokenizationReadScope) -> Boolean
    ) -> TokenizationReadOutcome,
) {
    private class Selection(
        val handle: TokenizationNoteSelection,
        val authorized: (TokenizationReadScope) -> Boolean,
    )
    private class Attempt(val selection: Selection, val generation: Long, val job: Job)

    private val _state = MutableStateFlow(TokenizationNoteState())
    val state: StateFlow<TokenizationNoteState> = _state.asStateFlow()
    private var selected: Selection? = null
    private var inFlight: Attempt? = null
    private var generation = 0L

    init { coroutineScope.launch { sessions.collect { recheckSelection() } } }

    private fun isBorrower(scope: TokenizationReadScope): Boolean {
        val auth = sessions.value as? SessionState.Authenticated ?: return false
        return auth.role == BackendRole.BORROWER && auth.key == scope.session &&
            auth.uid == scope.session.uid && auth.uid.isNotBlank() && scope.session.generation > 0
    }

    @MainThread
    fun owns(expected: TokenizationNoteSelection): Boolean {
        val selection = selected ?: return false
        return selection.handle === expected && isBorrower(expected.scope) && selection.authorized(expected.scope)
    }

    /** One read on entry. Recomposition/re-entry with the same live selection does not read again. */
    @MainThread
    fun open(scope: TokenizationReadScope, authorized: (TokenizationReadScope) -> Boolean): TokenizationNoteSelection? {
        recheckSelection()
        if (!coroutineScope.isActive || scope.applicationId.isBlank() || !isBorrower(scope) ||
            !authorized(scope)) return null
        selected?.handle?.takeIf { it.scope == scope && owns(it) }?.let { return it }

        val old = inFlight
        inFlight = null
        val selection = Selection(TokenizationNoteSelection(scope), authorized)
        selected = selection
        // Reserve the new attempt before publishing to observers. Cancel only the obsolete job.
        start(selection)
        old?.job?.cancel()
        return selection.handle.takeIf(::owns)
    }

    /** Explicit user action only; overlapping reads are coalesced, not queued. */
    @MainThread
    fun refresh(expected: TokenizationNoteSelection) {
        recheckSelection()
        val selection = selected ?: return
        if (!owns(expected) || inFlight != null || !coroutineScope.isActive) return
        start(selection)
    }

    @MainThread
    fun close(expected: TokenizationNoteSelection) {
        if (selected?.handle === expected) clear()
    }

    /** Route calls on external application/list authorization changes (session is observed here). */
    @MainThread
    fun recheckSelection() {
        val handle = selected?.handle ?: return
        if (!owns(handle)) clear()
    }

    private fun start(selection: Selection) {
        lateinit var attempt: Attempt
        val job = coroutineScope.launch(start = CoroutineStart.LAZY) {
            if (!current(attempt)) return@launch
            try {
                val outcome = read(selection.handle.scope) { it == selection.handle.scope && current(attempt) }
                finish(attempt, if (isActive) outcome else null)
            } catch (cancelled: CancellationException) {
                finish(attempt, null)
                throw cancelled
            } catch (_: Exception) {
                finish(attempt, null)
            }
        }
        attempt = Attempt(selection, ++generation, job)
        inFlight = attempt
        _state.value = TokenizationNoteState(selection.handle, loading = true)
        if (current(attempt)) job.start()
        else {
            if (inFlight === attempt) inFlight = null
            job.cancel()
            recheckSelection()
        }
    }

    private fun current(attempt: Attempt): Boolean = inFlight === attempt &&
        generation == attempt.generation && owns(attempt.selection.handle)

    private fun finish(attempt: Attempt, outcome: TokenizationReadOutcome?) {
        if (!current(attempt)) {
            recheckSelection()
            return
        }
        val selection = attempt.selection.handle
        inFlight = null
        val status = (outcome as? TokenizationReadOutcome.Current)
            ?.takeIf { it.scope == selection.scope }?.status ?: MortgageNoteStatus.UNAVAILABLE
        _state.value = TokenizationNoteState(selection, status = status)
    }

    private fun clear() {
        val old = inFlight
        inFlight = null
        selected = null
        generation++
        _state.value = TokenizationNoteState()
        old?.job?.cancel()
    }
}
