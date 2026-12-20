package com.mortgee.al_mobile.ui.payment

import androidx.annotation.MainThread
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.network.appraisalApplicationIdPattern
import com.mortgee.al_mobile.data.repository.AppraisalRequestScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.loan.ApplicationStatusUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun SessionState.matchesAppraisalBorrower(owner: SessionKey): Boolean =
    this is SessionState.Authenticated && role == BackendRole.BORROWER &&
        key == owner && uid == owner.uid && uid.isNotBlank() && owner.generation > 0

/** ALCore list is borrower-filtered and exposes borrowerId; require the explicit owner
 * as well as a unique APPLIED row. Missing or contradictory ownership fails closed. */
internal fun eligibleAppraisalRow(owner: SessionKey, rows: List<ApplicationStatusDto>, applicationId: String): Boolean {
    if (!appraisalApplicationIdPattern.matches(applicationId)) return false
    val row = rows.singleOrNull { it.applicationId == applicationId } ?: return false
    return row.borrowerId == owner.uid && owner.uid.isNotBlank() &&
        row.lifecycleStatus == "APPLIED" && row.underwriterDecision == null
}

internal fun eligibleAppraisalScope(
    owner: SessionKey,
    liveSession: SessionState?,
    statusOpenOwner: SessionKey?,
    statusState: ApplicationStatusUiState,
    applicationId: String,
    hostAvailable: Boolean,
): AppraisalRequestScope? {
    if (!hostAvailable || liveSession?.matchesAppraisalBorrower(owner) != true ||
        statusOpenOwner != owner) return null
    val loaded = statusState as? ApplicationStatusUiState.Loaded ?: return null
    if (loaded.owner != owner || !eligibleAppraisalRow(owner, loaded.rows, applicationId)) return null
    return AppraisalRequestScope(owner, applicationId)
}

/** Opaque object identity differentiates a reopened application from a stale Back callback. */
internal class AppraisalStatusSelection(val scope: AppraisalRequestScope)

internal class AppraisalStatusSelectionGate {
    private val _current = MutableStateFlow<AppraisalStatusSelection?>(null)
    val current: StateFlow<AppraisalStatusSelection?> = _current.asStateFlow()

    @MainThread
    fun open(scope: AppraisalRequestScope): Boolean {
        if (_current.value != null) return false
        _current.value = AppraisalStatusSelection(scope)
        return true
    }

    fun isCurrent(selection: AppraisalStatusSelection): Boolean = _current.value === selection

    @MainThread
    fun close(selection: AppraisalStatusSelection): Boolean {
        if (!isCurrent(selection)) return false
        _current.value = null
        return true
    }
}
