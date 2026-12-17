package com.mortgee.al_mobile.ui.loan

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.model.LoanField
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
    payslipCameraFlow: PayslipCameraFlow? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val key = authenticatedState.key
    val isBorrower = authenticatedState.role == BackendRole.BORROWER
    val activePayslipFlow = if (isBorrower) payslipCameraFlow else null
    val isEditingOwnDraft = isBorrower && state.owner == key && state.phase == LoanPhase.EDITING
    val showDiscardDialogState = rememberSaveable(key) { mutableStateOf(false) }
    var showDiscardDialog by showDiscardDialogState

    LaunchedEffect(activePayslipFlow, key, isEditingOwnDraft) {
        if (activePayslipFlow != null && !isEditingOwnDraft) {
            activePayslipFlow.abandon(key)
        }
    }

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
                    activePayslipFlow?.abandon(key)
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

        val reviewState = activePayslipFlow?.reviewState?.collectAsStateWithLifecycle()?.value
            ?: PayslipReviewState.Idle
        val payslipScanUiState = if (isEditingOwnDraft && activePayslipFlow != null) {
            when {
                reviewState is PayslipReviewState.Reading && reviewState.owner == key ->
                    PayslipScanUiState.Reading
                reviewState is PayslipReviewState.Failed && reviewState.owner == key ->
                    PayslipScanUiState.AnalysisFailed
                activePayslipFlow.cameraErrorOwner == key ->
                    PayslipScanUiState.CameraError
                else -> PayslipScanUiState.Idle
            }
        } else {
            PayslipScanUiState.Idle
        }

        val handleBack: () -> Unit = {
            when (state.phase) {
                LoanPhase.SENDING -> Unit
                LoanPhase.EDITING -> {
                    if (state.draft.hasUnsavedChanges()) {
                        showDiscardDialog = true
                    } else {
                        showDiscardDialog = false
                        activePayslipFlow?.abandon(key)
                        viewModel.close(key)
                    }
                }
                LoanPhase.RECEIPT,
                LoanPhase.UNCONFIRMED,
                LoanPhase.DENIED,
                -> {
                    showDiscardDialog = false
                    activePayslipFlow?.abandon(key)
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
            onSubmit = {
                activePayslipFlow?.abandon(key)
                viewModel.submit(key)
            },
            onBack = handleBack,
            modifier = modifier,
            onScanPayslip = if (activePayslipFlow != null && isEditingOwnDraft) {
                { activePayslipFlow.startScan(key) }
            } else {
                null
            },
            payslipScanUiState = payslipScanUiState,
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
                            activePayslipFlow?.abandon(key)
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

        if (
            !showDiscardDialog &&
            activePayslipFlow != null &&
            isEditingOwnDraft &&
            reviewState is PayslipReviewState.Ready &&
            reviewState.owner == key
        ) {
            val expectedReady = reviewState
            PayslipReviewDialog(
                result = expectedReady.result,
                onApplyEstimate = { amount ->
                    val latest = viewModel.state.value
                    val expectedEstimate = expectedReady.result.annualGrossEstimate
                        ?.takeIf { it.signum() > 0 }
                    if (
                        !showDiscardDialogState.value &&
                        latest.owner == key &&
                        latest.phase == LoanPhase.EDITING &&
                        expectedEstimate != null &&
                        amount == expectedEstimate
                    ) {
                        val consumed = activePayslipFlow.consumeReady(key, expectedReady)
                        val consumedEstimate = consumed?.annualGrossEstimate
                            ?.takeIf { it.signum() > 0 }
                        if (consumedEstimate != null) {
                            viewModel.edit(key, LoanField.INCOME, consumedEstimate.toPlainString())
                        }
                    }
                },
                onDismiss = {
                    if (!showDiscardDialogState.value) {
                        activePayslipFlow.consumeReady(key, expectedReady)
                    }
                },
            )
        }
    }
}
