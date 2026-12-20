package com.mortgee.al_mobile.ui.reviews

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.ReviewFeedbackApi
import com.mortgee.al_mobile.data.repository.ReviewFeedbackRepository
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Obtain in the authenticated parent scope, not inside a disposable review destination. */
@HiltViewModel
internal class ReviewRouteViewModel @Inject constructor(
    apiClient: ApiClient,
    seam: PrivateTokenSeam,
    sessionOwner: SessionOwner,
) : ViewModel() {
    val sessions = sessionOwner.sessionState
    private val repository = ReviewFeedbackRepository(
        ReviewFeedbackApi.create(apiClient.retrofit), seam, sessionOwner,
    )
    val draftOwner = ReviewDraftOwner(sessions, viewModelScope, repository::submit)
}

/** The authenticated parent supplies its existing lifecycle-scoped instance explicitly. */
@Composable
internal fun ReviewRoute(
    expectedOwner: SessionKey,
    viewModel: ReviewRouteViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ReviewRouteContent(expectedOwner, viewModel.draftOwner, viewModel.sessions, onBack, modifier)
}

private data class LeavePrompt(val snapshot: ReviewDraft, val preserve: Boolean)

private fun ReviewDraft.hasPendingOutcome(): Boolean =
    status == ReviewDraftStatus.Sending || status == ReviewDraftStatus.Unconfirmed

@Composable
internal fun ReviewRouteContent(
    expectedOwner: SessionKey,
    owner: ReviewDraftOwner,
    sessions: StateFlow<SessionState>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val draft by owner.state.collectAsStateWithLifecycle()
    // Observe real session state as well as draft owner, so account loss invalidates
    // render and dialog before an asynchronous owner cleanup can run.
    val session by sessions.collectAsStateWithLifecycle()
    val onExit = rememberUpdatedState(onBack)
    var prompt by remember(expectedOwner, owner, session.sessionKey) {
        mutableStateOf<LeavePrompt?>(null)
    }

    fun requestBack() {
        val latest = owner.state.value
        if (!owner.owns(expectedOwner, latest)) {
            prompt = null
            onExit.value()
        } else if (latest.hasPendingOutcome()) {
            prompt = LeavePrompt(latest, preserve = true)
        } else if (latest.rating != null || latest.comment.isNotEmpty()) {
            prompt = LeavePrompt(latest, preserve = false)
        } else {
            prompt = null
            onExit.value()
        }
    }

    BackHandler { requestBack() }
    ReviewScreen(
        expectedOwner = expectedOwner,
        state = draft,
        owns = { key, snapshot -> session.sessionKey == key && owner.owns(key, snapshot) },
        onRating = owner::selectRating,
        onComment = owner::setComment,
        onSubmit = owner::submit,
        onBack = ::requestBack,
        modifier = modifier,
    )

    val activePrompt = prompt
    if (activePrompt != null && session.sessionKey == expectedOwner && owner.owns(expectedOwner, draft)) {
        AlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text(stringResource(if (activePrompt.preserve) R.string.review_pending_leave_title else R.string.review_discard_title)) },
            text = { Text(stringResource(if (activePrompt.preserve) R.string.review_pending_leave_message else R.string.review_discard_message)) },
            confirmButton = {
                TextButton(onClick = {
                    if (prompt !== activePrompt || !owner.owns(expectedOwner, owner.state.value)) return@TextButton
                    prompt = null
                    // A change while the dialog is visible must not discard a newer draft.
                    if (activePrompt.preserve || owner.discard(expectedOwner, activePrompt.snapshot)) {
                        onExit.value()
                    } else requestBack()
                }) {
                    Text(stringResource(if (activePrompt.preserve) R.string.review_pending_leave_action else R.string.review_discard_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { prompt = null }) {
                    Text(stringResource(if (activePrompt.preserve) R.string.review_stay else R.string.review_keep_editing))
                }
            },
        )
    }
}
