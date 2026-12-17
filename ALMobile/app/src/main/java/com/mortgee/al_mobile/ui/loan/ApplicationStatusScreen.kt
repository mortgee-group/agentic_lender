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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.network.ApplicationStatusDto

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApplicationStatusScreen(
    state: ApplicationStatusUiState,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenContacts: ((String) -> Unit)? = null,
) {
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
                            }
                        }
                    }
                }
            }
        }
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
