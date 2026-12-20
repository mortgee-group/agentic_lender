package com.mortgee.al_mobile.ui.note

import androidx.annotation.MainThread
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.repository.TokenizationReadScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.loan.ApplicationStatusUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun SessionState.matchesNoteBorrower(owner: SessionKey): Boolean =
    this is SessionState.Authenticated && role == BackendRole.BORROWER &&
        key == owner && uid == owner.uid && uid.isNotBlank() && owner.generation > 0

/** ALCore filters GET /applications for borrowers and includes borrowerId.
 * Require an actual string owner, a unique current row, and no inferred lifecycle restriction.
 * A pending, rejected or closed loan can legitimately have no returned note record. */
internal fun eligibleNoteRow(owner: SessionKey, rows: List<ApplicationStatusDto>, applicationId: String): Boolean {
    if (applicationId.isBlank() || owner.uid.isBlank() || owner.generation <= 0) return false
    val row = rows.singleOrNull { it.applicationId == applicationId } ?: return false
    return (row.rawBorrowerId as? String) == owner.uid
}

internal fun eligibleTokenizationScope(
    owner: SessionKey,
    liveSession: SessionState?,
    statusOpenOwner: SessionKey?,
    statusState: ApplicationStatusUiState,
    applicationId: String,
    hostAvailable: Boolean,
): TokenizationReadScope? {
    if (!hostAvailable || liveSession?.matchesNoteBorrower(owner) != true ||
        statusOpenOwner != owner) return null
    val loaded = statusState as? ApplicationStatusUiState.Loaded ?: return null
    if (loaded.owner != owner || !eligibleNoteRow(owner, loaded.rows, applicationId)) return null
    return TokenizationReadScope(owner, applicationId)
}

/** The object itself is the unique opaque host route token. */
internal class TokenizationNoteStatusSelection(val scope: TokenizationReadScope)

internal class TokenizationNoteStatusSelectionGate {
    private val _current = MutableStateFlow<TokenizationNoteStatusSelection?>(null)
    val current: StateFlow<TokenizationNoteStatusSelection?> = _current.asStateFlow()

    @MainThread
    fun open(scope: TokenizationReadScope): Boolean {
        if (_current.value != null) return false
        _current.value = TokenizationNoteStatusSelection(scope)
        return true
    }

    fun isCurrent(selection: TokenizationNoteStatusSelection): Boolean = _current.value === selection

    @MainThread
    fun close(selection: TokenizationNoteStatusSelection): Boolean {
        if (!isCurrent(selection)) return false
        _current.value = null
        return true
    }
}
