package com.mortgee.al_mobile.ui.support

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.session.SessionKey

/** Scope the ViewModel to the borrower host so leaving an uncertain request preserves its lock. */
@Composable
internal fun SupportRoute(
    expectedOwner: SessionKey,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SupportViewModel = hiltViewModel(),
) {
    val draft = viewModel.state.collectAsStateWithLifecycle().value
    val current = viewModel.owns(expectedOwner, draft)
    var confirming by remember(expectedOwner, draft, current) { mutableStateOf(false) }
    val back: () -> Unit = {
        if (!current) {
            onBack()
        } else {
            when (viewModel.back(expectedOwner, draft)) {
                SupportBack.Leave -> onBack()
                SupportBack.ConfirmDiscard -> confirming = true
                SupportBack.Stay -> Unit
            }
        }
    }
    BackHandler(onBack = back)
    SupportFormScreen(
        expectedOwner = expectedOwner.takeIf { current },
        draft = draft,
        onEdit = { snapshot, subject, message ->
            if (!confirming) viewModel.edit(expectedOwner, snapshot, subject, message)
        },
        onSubmit = { snapshot ->
            if (!confirming) viewModel.submit(expectedOwner, snapshot)
        },
        onBack = back,
        modifier = modifier,
    )
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.support_discard_title)) },
            text = { Text(stringResource(R.string.support_discard_detail)) },
            dismissButton = {
                TextButton(onClick = { confirming = false }) {
                    Text(stringResource(R.string.support_keep_editing))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (confirming && viewModel.discard(expectedOwner, draft)) {
                        confirming = false
                        onBack()
                    }
                }) {
                    Text(stringResource(R.string.support_discard_leave))
                }
            },
        )
    }
}
