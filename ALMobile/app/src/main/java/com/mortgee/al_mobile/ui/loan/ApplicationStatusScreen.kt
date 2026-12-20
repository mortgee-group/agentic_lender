package com.mortgee.al_mobile.ui.loan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mortgee.al_mobile.ui.note.eligibleNoteRow
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.network.ApprovalLikelihood
import com.mortgee.al_mobile.ui.payment.eligibleAppraisalRow
import java.text.NumberFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApplicationStatusScreen(
    state: ApplicationStatusUiState,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenContacts: ((String) -> Unit)? = null,
    onOpenDigitalLoanNote: ((String) -> Unit)? = null,
    onOpenAppraisalPayment: ((String) -> Unit)? = null,
) {
    val locale = LocalConfiguration.current.locales[0]
    val percent = remember(locale) {
        NumberFormat.getPercentInstance(locale).apply { maximumFractionDigits = 2 }
    }
    val unavailable = stringResource(R.string.application_status_not_available)
    fun formatRatio(points: Double?): String =
        points?.let { percent.format(it / 100.0) } ?: unavailable

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.application_status_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.application_status_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (state) {
                ApplicationStatusUiState.Idle, is ApplicationStatusUiState.Loading -> item {
                    Text(stringResource(R.string.application_status_loading))
                }
                is ApplicationStatusUiState.Failed -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.application_status_error))
                        Button(onClick = onRetry) {
                            Text(stringResource(R.string.application_status_retry))
                        }
                    }
                }
                is ApplicationStatusUiState.Loaded -> {
                    if (state.rows.isEmpty()) {
                        item { Text(stringResource(R.string.application_status_empty)) }
                    }
                    items(state.rows) { row ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    stringResource(statusLabel(row)),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    stringResource(R.string.application_status_id, row.applicationId),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (onOpenContacts != null) {
                                    val contactsDescription = stringResource(
                                        R.string.application_status_contacts_for,
                                        row.applicationId,
                                    )
                                    OutlinedButton(
                                        onClick = { onOpenContacts(row.applicationId) },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = contactsDescription },
                                    ) {
                                        Text(stringResource(R.string.application_status_contacts))
                                    }
                                }
                                if (onOpenDigitalLoanNote != null &&
                                    eligibleNoteRow(state.owner, state.rows, row.applicationId)
                                ) {
                                    val description = stringResource(R.string.note_status_action_for, row.applicationId)
                                    OutlinedButton(
                                        onClick = { onOpenDigitalLoanNote(row.applicationId) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                            .semantics { contentDescription = description },
                                    ) {
                                        Text(stringResource(R.string.note_status_action))
                                    }
                                }
                                if (onOpenAppraisalPayment != null &&
                                    eligibleAppraisalRow(state.owner, state.rows, row.applicationId)
                                ) {
                                    val paymentDescription = stringResource(
                                        R.string.appraisal_status_action_for, row.applicationId,
                                    )
                                    OutlinedButton(
                                        onClick = { onOpenAppraisalPayment(row.applicationId) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                            .semantics { contentDescription = paymentDescription },
                                    ) {
                                        Text(stringResource(R.string.appraisal_status_action))
                                    }
                                }
                                Text(
                                    stringResource(R.string.application_status_ltv, formatRatio(row.estimatedLtv)),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    stringResource(R.string.application_status_dti, formatRatio(row.dti)),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    stringResource(
                                        R.string.application_status_likelihood,
                                        stringResource(approvalLikelihoodLabel(row)),
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun approvalLikelihoodLabel(row: ApplicationStatusDto): Int {
    if (row.underwriterDecision == "APPROVED" || row.underwriterDecision == "REJECTED") {
        return R.string.application_status_likelihood_not_applicable
    }
    return when (row.lifecycleStatus) {
        "UNDERWRITER_APPROVED", "FUNDED", "CLOSED" ->
            R.string.application_status_likelihood_not_applicable
        "AI_DELIBERATED" -> {
            if (row.underwriterDecision != null) {
                R.string.application_status_not_available
            } else {
                when (row.approvalLikelihood) {
                    ApprovalLikelihood.HIGH -> R.string.application_status_likelihood_high
                    ApprovalLikelihood.MEDIUM -> R.string.application_status_likelihood_medium
                    ApprovalLikelihood.LOW -> R.string.application_status_likelihood_low
                    null -> R.string.application_status_not_available
                }
            }
        }
        else -> R.string.application_status_not_available
    }
}

private fun statusLabel(row: ApplicationStatusDto): Int {
    if (row.underwriterDecision == "REJECTED") return R.string.application_status_rejected
    return when (row.lifecycleStatus) {
        "APPLIED" -> R.string.application_status_submitted
        "AI_DELIBERATED" -> R.string.application_status_reviewed
        "UNDERWRITER_APPROVED" -> R.string.application_status_approved
        "FUNDED" -> R.string.application_status_funded
        "CLOSED" -> R.string.application_status_closed
        else -> R.string.application_status_unknown
    }
}
