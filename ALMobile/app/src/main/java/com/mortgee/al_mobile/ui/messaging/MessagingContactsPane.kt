package com.mortgee.al_mobile.ui.messaging

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.network.ConversationType

@Composable
internal fun MessagingContactsPane(
    state: MessagingContactsUiState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectConversation: ((ConversationType) -> Unit)? = null,
    isConversationActionBusy: Boolean = false,
    disabledConversationTypes: Set<ConversationType> = emptySet(),
    conversationStatusMessage: String? = null,
    onRetryConversationVerification: (() -> Unit)? = null,
) {
    if (state.status == ContactsStatus.Idle) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 480.dp)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Application contacts",
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        Column(
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (val status = state.status) {
                ContactsStatus.Idle -> Unit
                ContactsStatus.Loading -> Text("Loading contacts…")
                ContactsStatus.Empty -> Text("No contacts are available yet.")
                ContactsStatus.Unsupported -> Text("This app can’t display the available contact types.")
                ContactsStatus.Unavailable -> Text("Contacts are unavailable for this application.")
                ContactsStatus.SignInRequired -> Text("Sign in to view your contacts.")
                ContactsStatus.Stale -> Text("Your session changed. Reopen the application to view contacts.")
                ContactsStatus.TransientFailure -> Text("Couldn’t load contacts. Please try again.")
                is ContactsStatus.Available -> {
                    for (contact in status.contacts) {
                        val (label, conversationType, actionLabelRes) = when (contact.conversationType) {
                            ConversationType.BROKER.name -> Triple(
                                "Broker",
                                ConversationType.BROKER,
                                R.string.application_status_contacts_message_broker,
                            )
                            ConversationType.UNDERWRITER.name -> Triple(
                                "Lending officer",
                                ConversationType.UNDERWRITER,
                                R.string.application_status_contacts_message_underwriter,
                            )
                            else -> continue
                        }
                        Card(modifier = Modifier.fillMaxWidth()) {
                            if (onSelectConversation == null) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.padding(16.dp),
                                )
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Button(
                                        onClick = { onSelectConversation(conversationType) },
                                        enabled = !isConversationActionBusy &&
                                            conversationType !in disabledConversationTypes,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(actionLabelRes))
                                    }
                                }
                            }
                        }
                    }
                    if (!conversationStatusMessage.isNullOrBlank()) {
                        Text(
                            text = conversationStatusMessage,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
        if (state.canRetry) {
            Button(
                onClick = onRetry,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text("Retry")
            }
        }
        if (state.status is ContactsStatus.Available && onRetryConversationVerification != null) {
            Button(
                onClick = onRetryConversationVerification,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.application_status_contacts_verify_retry))
            }
        }
    }
}
