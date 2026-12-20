package com.mortgee.al_mobile.ui.reviews

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.network.ReviewFeedbackRequest
import com.mortgee.al_mobile.data.session.SessionKey

private const val REVIEW_COMMENT_LIMIT = 1000

private fun ReviewDraft.canEdit(): Boolean =
    status !in setOf(ReviewDraftStatus.Sending, ReviewDraftStatus.Unconfirmed)

private fun ReviewDraft.canSubmit(): Boolean =
    canEdit() && status != ReviewDraftStatus.Confirmed &&
        rating?.let { ReviewFeedbackRequest.fromDraft(it, comment) } != null

/** Standalone render-only screen; owner/route retains draft and checks actual session. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReviewScreen(
    expectedOwner: SessionKey,
    state: ReviewDraft,
    owns: (SessionKey, ReviewDraft) -> Boolean,
    onRating: (SessionKey, Int) -> Unit,
    onComment: (SessionKey, String) -> Unit,
    onSubmit: (SessionKey) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestState = rememberUpdatedState(state)
    val latestOwns = rememberUpdatedState(owns)
    val latestRating = rememberUpdatedState(onRating)
    val latestComment = rememberUpdatedState(onComment)
    val latestSubmit = rememberUpdatedState(onSubmit)
    val current = state.owner == expectedOwner && owns(expectedOwner, state)
    val target = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
    Column(
        modifier = modifier.fillMaxSize().safeDrawingPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack, modifier = target) { Text(stringResource(R.string.review_back)) }
        Text(stringResource(R.string.review_title), style = MaterialTheme.typography.headlineSmall)
        if (!current) {
            ReviewStatusText(stringResource(R.string.review_unavailable))
            return@Column
        }
        Text(stringResource(R.string.review_rating_label), style = MaterialTheme.typography.titleMedium)
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (rating in 1..5) {
                val selected = state.rating == rating
                Row(
                    modifier = target.selectable(
                        selected = selected,
                        enabled = state.canEdit(),
                        role = Role.RadioButton,
                        onClick = {
                            val latest = latestState.value
                            if (latest.owner == expectedOwner && latestOwns.value(expectedOwner, latest) &&
                                latest.canEdit()
                            ) latestRating.value(expectedOwner, rating)
                        },
                    ).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = null, enabled = state.canEdit())
                    Text(stringResource(R.string.review_rating_option, rating))
                }
            }
        }
        if (state.rating !in 1..5 && state.status != ReviewDraftStatus.Confirmed) {
            Text(stringResource(R.string.review_rating_required), style = MaterialTheme.typography.bodySmall)
        }

        val normalized = state.comment.trim { it.isWhitespace() || it == '\u0085' }
        val count = normalized.codePointCount(0, normalized.length)
        val overLimit = count > REVIEW_COMMENT_LIMIT
        OutlinedTextField(
            value = state.comment,
            onValueChange = { raw ->
                val latest = latestState.value
                if (latest.owner == expectedOwner && latestOwns.value(expectedOwner, latest) &&
                    latest.canEdit()
                ) latestComment.value(expectedOwner, raw)
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = state.canEdit(),
            label = { Text(stringResource(R.string.review_comment_label)) },
            minLines = 3,
            maxLines = 6,
            isError = overLimit,
            supportingText = {
                Column {
                    Text(stringResource(R.string.review_comment_count, count, REVIEW_COMMENT_LIMIT))
                    if (overLimit) Text(stringResource(R.string.review_comment_too_long))
                }
            },
        )
        Text(stringResource(R.string.review_comment_privacy), style = MaterialTheme.typography.bodySmall)

        when (state.status) {
            ReviewDraftStatus.Idle -> Unit
            ReviewDraftStatus.Sending -> {
                CircularProgressIndicator(modifier = Modifier.sizeIn(maxWidth = 32.dp, maxHeight = 32.dp))
                ReviewStatusText(stringResource(R.string.review_sending))
            }
            ReviewDraftStatus.Confirmed -> ReviewStatusText(stringResource(R.string.review_confirmed))
            ReviewDraftStatus.Unconfirmed -> ReviewStatusText(stringResource(R.string.review_unconfirmed), error = true)
            ReviewDraftStatus.Invalid -> ReviewStatusText(stringResource(R.string.review_invalid), error = true)
            ReviewDraftStatus.Denied -> ReviewStatusText(stringResource(R.string.review_denied), error = true)
            ReviewDraftStatus.NotSent -> ReviewStatusText(stringResource(R.string.review_not_sent), error = true)
        }
        Button(
            enabled = state.canSubmit(),
            onClick = {
                val latest = latestState.value
                if (latest.owner == expectedOwner && latestOwns.value(expectedOwner, latest) &&
                    latest.canSubmit()
                ) latestSubmit.value(expectedOwner)
            },
            modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp),
        ) {
            Text(stringResource(R.string.review_submit))
        }
    }
}

@Composable
private fun ReviewStatusText(message: String, error: Boolean = false) {
    Text(
        message,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.bodyMedium,
    )
}
