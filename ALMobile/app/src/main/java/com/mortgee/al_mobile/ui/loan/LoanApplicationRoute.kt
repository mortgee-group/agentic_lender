package com.mortgee.al_mobile.ui.loan

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.landing.AuthenticatedLandingScreen

internal fun LoanDraft.hasUnsavedChanges(): Boolean =
    hasDebt != null || values.values.any { it.isNotBlank() }

@Composable
fun LoanApplicationRoute(
    authenticatedState: SessionState.Authenticated,
    onSignOut: (() -> Unit)?,
    modifier: Modifier = Modifier,
    viewModel: LoanApplicationViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val key = authenticatedState.key
    var showDiscardDialog by rememberSaveable(key) { mutableStateOf(false) }

    if (state.phase == LoanPhase.CLOSED || state.owner != key) {
        if (showDiscardDialog) {
            showDiscardDialog = false
        }
        val statusViewModel: ApplicationStatusViewModel = hiltViewModel()
        val openOwner by statusViewModel.openOwner.collectAsStateWithLifecycle()
        if (openOwner == key) {
            val statuses by statusViewModel.state.collectAsStateWithLifecycle()
            val close = { statusViewModel.close(key) }

            BackHandler(onBack = close)
            ApplicationStatusScreen(
                state = statuses.takeIf { it.owner == key } ?: ApplicationStatusUiState.Loading(key),
                onRetry = { statusViewModel.load(key) },
                onBack = close,
                modifier = modifier,
            )
        } else {
            AuthenticatedLandingScreen(
                authenticatedState = authenticatedState,
                onSignOut = onSignOut,
                onStartLoanApplication = {
                    showDiscardDialog = false
                    viewModel.open(key)
                },
                onViewApplicationStatuses = { statusViewModel.open(key) },
                modifier = modifier,
            )
        }
    } else {
        if (state.phase != LoanPhase.EDITING && showDiscardDialog) {
            showDiscardDialog = false
        }

        val handleBack: () -> Unit = {
            when (state.phase) {
                LoanPhase.SENDING -> Unit
                LoanPhase.EDITING -> {
                    if (state.draft.hasUnsavedChanges()) {
                        showDiscardDialog = true
                    } else {
                        showDiscardDialog = false
                        viewModel.close(key)
                    }
                }
                LoanPhase.RECEIPT,
                LoanPhase.UNCONFIRMED,
                LoanPhase.DENIED,
                -> {
                    showDiscardDialog = false
                    viewModel.close(key)
                }
                else -> Unit
            }
        }

        BackHandler(enabled = true, onBack = handleBack)

        LoanApplicationScreen(
            state = state,
            onEdit = { field, text -> viewModel.edit(key, field, text) },
            onDebt = { yes -> viewModel.chooseDebt(key, yes) },
            onSubmit = { viewModel.submit(key) },
            onBack = handleBack,
            modifier = modifier,
        )

        if (showDiscardDialog && state.phase == LoanPhase.EDITING) {
            AlertDialog(
                onDismissRequest = { showDiscardDialog = false },
                title = { Text(text = "Leave this application?") },
                text = { Text(text = "Your entries will be lost if you leave now.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showDiscardDialog = false
                            viewModel.close(key)
                        },
                    ) {
                        Text(text = "Discard and leave")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { showDiscardDialog = false },
                    ) {
                        Text(text = "Keep editing")
                    }
                },
            )
        }
    }
}
