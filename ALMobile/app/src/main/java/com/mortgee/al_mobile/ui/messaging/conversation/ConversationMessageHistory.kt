package com.mortgee.al_mobile.ui.messaging.conversation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Immutable
data class ConversationMessageItem(
    val stableKey: String,
    val isAuthoredByMe: Boolean,
    val body: String,
    val formattedTime: String,
)

@Immutable
data class ConversationMessageHistoryLabels(
    val loadingMessage: String,
    val emptyMessage: String,
    val unavailableMessage: String,
    val outgoingAuthorLabel: String,
    val incomingAuthorLabel: String,
)

@Immutable
sealed interface ConversationMessageHistoryState {
    data object Loading : ConversationMessageHistoryState
    data object Empty : ConversationMessageHistoryState
    data object Unavailable : ConversationMessageHistoryState

    @Immutable
    data class Loaded(
        val messages: List<ConversationMessageItem>,
    ) : ConversationMessageHistoryState
}

@Composable
fun ConversationMessageHistory(
    state: ConversationMessageHistoryState,
    labels: ConversationMessageHistoryLabels,
    modifier: Modifier = Modifier,
    newestFirst: Boolean = false,
) {
    // The thread keys this scope by session and conversation. Retain the anchor through Loading.
    val threadList = if (newestFirst) rememberLazyListState() else null
    when (state) {
        ConversationMessageHistoryState.Loading -> {
            HistoryStatusContainer(modifier = modifier) {
                Column(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator()
                    Text(
                        text = labels.loadingMessage,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        softWrap = true,
                    )
                }
            }
        }

        ConversationMessageHistoryState.Empty -> {
            HistoryStatusText(
                text = labels.emptyMessage,
                modifier = modifier,
            )
        }

        ConversationMessageHistoryState.Unavailable -> {
            HistoryStatusText(
                text = labels.unavailableMessage,
                modifier = modifier,
            )
        }

        is ConversationMessageHistoryState.Loaded -> {
            if (state.messages.isEmpty()) {
                HistoryStatusText(
                    text = labels.emptyMessage,
                    modifier = modifier,
                )
            } else {
                val listState = threadList ?: rememberLazyListState()
                if (newestFirst) {
                    val newestKey = state.messages.first().stableKey
                    // Sample before the keyed list remeasures. Older readers keep their anchor.
                    val follow = remember(newestKey) { listState.firstVisibleItemIndex <= 1 }
                    LaunchedEffect(newestKey) {
                        if (follow) listState.scrollToItem(0)
                    }
                }
                LazyColumn(
                    state = listState,
                    reverseLayout = newestFirst,
                    modifier = modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(
                        12.dp,
                        if (newestFirst) Alignment.Bottom else Alignment.Top,
                    ),
                ) {
                    items(
                        items = state.messages,
                        key = { item -> item.stableKey },
                    ) { item ->
                        ConversationMessageRow(
                            item = item,
                            authorLabel = if (item.isAuthoredByMe) {
                                labels.outgoingAuthorLabel
                            } else {
                                labels.incomingAuthorLabel
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryStatusContainer(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun HistoryStatusText(
    text: String,
    modifier: Modifier = Modifier,
) {
    HistoryStatusContainer(modifier = modifier) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            softWrap = true,
        )
    }
}

@Composable
private fun ConversationMessageRow(
    item: ConversationMessageItem,
    authorLabel: String,
) {
    val isOutgoing = item.isAuthoredByMe
    val containerColor = if (isOutgoing) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (isOutgoing) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val bubbleShape = if (isOutgoing) {
        RoundedCornerShape(
            topStart = 16.dp,
            topEnd = 4.dp,
            bottomStart = 16.dp,
            bottomEnd = 16.dp,
        )
    } else {
        RoundedCornerShape(
            topStart = 4.dp,
            topEnd = 16.dp,
            bottomStart = 16.dp,
            bottomEnd = 16.dp,
        )
    }
    val border = if (isOutgoing) {
        null
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = if (isOutgoing) 32.dp else 0.dp,
                end = if (isOutgoing) 0.dp else 32.dp,
            ),
        horizontalArrangement = if (isOutgoing) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            shape = bubbleShape,
            color = containerColor,
            contentColor = contentColor,
            border = border,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = authorLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = contentColor,
                    softWrap = true,
                )
                Text(
                    text = item.body,
                    style = MaterialTheme.typography.bodyLarge,
                    color = contentColor,
                    softWrap = true,
                )
                Text(
                    text = item.formattedTime,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor,
                    softWrap = true,
                )
            }
        }
    }
}
