package com.mortgee.al_mobile.ui.note

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.repository.MortgageNoteStatus

/** Standalone read-only panel. The route opens/closes the trusted selection externally. */
@Composable
internal fun TokenizationNotePanel(
    expected: TokenizationNoteSelection,
    owner: TokenizationNoteOwner,
    modifier: Modifier = Modifier,
) {
    val state by owner.state.collectAsStateWithLifecycle()
    TokenizationNotePanelContent(expected, state, owns = owner::owns, onRefresh = owner::refresh, modifier = modifier)
}

@Composable
internal fun TokenizationNotePanelContent(
    expected: TokenizationNoteSelection,
    state: TokenizationNoteState,
    owns: (TokenizationNoteSelection) -> Boolean,
    onRefresh: (TokenizationNoteSelection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestState = rememberUpdatedState(state)
    val latestOwns = rememberUpdatedState(owns)
    val latestRefresh = rememberUpdatedState(onRefresh)
    val current = state.selection === expected && owns(expected)

    Card(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.note_title), style = MaterialTheme.typography.titleMedium)
            if (!current) {
                NoteStatusText(stringResource(R.string.note_unavailable))
                return@Column
            }
            if (state.loading) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                NoteStatusText(stringResource(R.string.note_loading))
            } else {
                val label = when (state.status) {
                    MortgageNoteStatus.PENDING -> R.string.note_pending
                    MortgageNoteStatus.COMPLETED_STORED -> R.string.note_completed_stored
                    MortgageNoteStatus.NOT_RETURNED -> R.string.note_not_returned
                    MortgageNoteStatus.DENIED -> R.string.note_denied
                    MortgageNoteStatus.UNAVAILABLE, null -> R.string.note_unavailable
                }
                NoteStatusText(stringResource(label))
                if (state.status == MortgageNoteStatus.COMPLETED_STORED) {
                    Text(stringResource(R.string.note_completed_explanation),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            OutlinedButton(
                enabled = !state.loading,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                onClick = {
                    val latest = latestState.value
                    if (latest.selection === expected && !latest.loading && latestOwns.value(expected)) {
                        latestRefresh.value(expected)
                    }
                },
            ) { Text(stringResource(R.string.note_refresh)) }
        }
    }
}

@Composable
private fun NoteStatusText(message: String) {
    Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium)
}
