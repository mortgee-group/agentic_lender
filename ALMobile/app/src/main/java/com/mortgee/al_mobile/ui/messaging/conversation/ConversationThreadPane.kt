package com.mortgee.al_mobile.ui.messaging.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.session.SessionKey
import java.text.DateFormat
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale

internal sealed interface ConversationThreadHistory {
    data object Loading : ConversationThreadHistory
    data object Empty : ConversationThreadHistory
    data object Unavailable : ConversationThreadHistory

    /** Authoritative newest-first order. The thread places index zero at the bottom. */
    data class Loaded(val messages: List<ConversationThreadMessage>) : ConversationThreadHistory
}

internal data class ConversationThreadMessage(
    val conversationId: String,
    val messageId: String,
    val senderId: String,
    val body: String,
    val createdAt: String,
)

private fun String.isMissingId() = stripConversationMessage(this).isEmpty()

private fun ConversationThreadHistory.matches(owner: SessionKey, conversationId: String): Boolean {
    if (owner.uid.isMissingId() || owner.generation <= 0L || conversationId.isMissingId()) return false
    if (this !is ConversationThreadHistory.Loaded) return true
    val keys = mutableSetOf<String>()
    return messages.all {
        it.conversationId == conversationId && !it.messageId.isMissingId() &&
            !it.senderId.isMissingId() && keys.add(it.messageId)
    }
}

private val timestamp = Regex(
    """([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:[.][0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})""",
)

private fun ConversationThreadHistory.toHistoryState(
    uid: String,
    unknownTime: String,
): ConversationMessageHistoryState = when (this) {
    ConversationThreadHistory.Loading -> ConversationMessageHistoryState.Loading
    ConversationThreadHistory.Empty -> ConversationMessageHistoryState.Empty
    ConversationThreadHistory.Unavailable -> ConversationMessageHistoryState.Unavailable
    is ConversationThreadHistory.Loaded -> {
        val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
            isLenient = false
        }
        val display = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        ConversationMessageHistoryState.Loaded(messages.map { row ->
            val time = timestamp.matchEntire(row.createdAt)?.let { match ->
                val input = match.groupValues[1] + match.groupValues[2]
                val position = ParsePosition(0)
                parser.parse(input, position)?.takeIf { position.index == input.length }
            }
            ConversationMessageItem(
                stableKey = row.messageId,
                isAuthoredByMe = row.senderId == uid,
                body = row.body,
                formattedTime = if (time == null) unknownTime else display.format(time),
            )
        })
    }
}

/** The host must verify current session and exact conversation metadata before calling. */
@Composable
internal fun ConversationThreadPane(
    owner: SessionKey,
    conversationId: String,
    history: ConversationThreadHistory,
    draft: String,
    composerStatus: ConversationMessageComposerStatus,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val valid = history.matches(owner, conversationId)
    val rawCount = draft.codePointCount(0, draft.length)
    val ready = composerStatus == ConversationMessageComposerStatus.Ready
    val overflow = rawCount > CONVERSATION_MESSAGE_MAX_LENGTH
    val currentSend = rememberUpdatedState { session: SessionKey, id: String, raw: String ->
        if (valid && ready && !overflow && session == owner && id == conversationId &&
            raw == draft && stripConversationMessage(draft).isNotEmpty()
        ) {
            onSend()
        }
    }
    val refresh = stringResource(R.string.conversation_thread_refresh)
    val unknownTime = stringResource(R.string.conversation_thread_time_unknown)
    val target = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
    // The host window is edge-to-edge. safeDrawing includes system bars, cutouts and IME.
    Column(modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onBack, modifier = target) {
                Text(stringResource(R.string.conversation_thread_back))
            }
            if (valid && composerStatus != ConversationMessageComposerStatus.Unconfirmed) {
                TextButton(onClick = onRefresh, modifier = target) { Text(refresh) }
            }
        }
        key(owner, conversationId) {
            val state = remember(valid, owner, conversationId, history, unknownTime) {
                if (valid) history.toHistoryState(owner.uid, unknownTime)
                else ConversationMessageHistoryState.Unavailable
            }
            ConversationMessageHistory(
                state = state,
                newestFirst = true,
                labels = ConversationMessageHistoryLabels(
                    loadingMessage = stringResource(R.string.conversation_thread_loading),
                    emptyMessage = stringResource(R.string.conversation_thread_empty),
                    unavailableMessage = stringResource(R.string.conversation_thread_unavailable),
                    outgoingAuthorLabel = stringResource(R.string.conversation_thread_me),
                    incomingAuthorLabel = stringResource(R.string.conversation_thread_other),
                ),
                modifier = Modifier.weight(1f),
            )
            if (valid) {
                val count = stringResource(
                    R.string.conversation_thread_count, rawCount, CONVERSATION_MESSAGE_MAX_LENGTH,
                )
                val error = stringResource(R.string.conversation_thread_overflow)
                val message = stringResource(R.string.conversation_thread_message)
                val send = stringResource(R.string.conversation_thread_send)
                // The leaf would enable Send for a trimmed body that fits the limit.
                if (ready && overflow && validateConversationMessageDraft(draft) is ConversationMessageValidation.Valid) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        OutlinedTextField(
                            value = draft,
                            onValueChange = onDraftChange,
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 6,
                            isError = true,
                            label = { Text(message) },
                            supportingText = { Column { Text(error); Text(count) } },
                        )
                        Button(onClick = {}, enabled = false, modifier = target) { Text(send) }
                    }
                } else {
                    ConversationMessageComposer(
                        draft = draft,
                        status = composerStatus,
                        labels = ConversationMessageComposerLabels(
                            messageLabel = message,
                            sendActionLabel = send,
                            sendingActionLabel = stringResource(R.string.conversation_thread_sending),
                            refreshActionLabel = refresh,
                            blankSupportingText = if (overflow) error else stringResource(R.string.conversation_thread_blank),
                            readySupportingText = stringResource(R.string.conversation_thread_ready),
                            sendingSupportingText = stringResource(R.string.conversation_thread_pending),
                            unconfirmedSupportingText = stringResource(R.string.conversation_thread_unknown),
                            unavailableSupportingText = stringResource(R.string.conversation_thread_disabled),
                            formatTooLongSupportingText = { _, _ -> error },
                            formatCodePointCount = { _, _ -> count },
                        ),
                        onDraftChange = onDraftChange,
                        onSend = { _ -> currentSend.value(owner, conversationId, draft) },
                        onRefresh = onRefresh,
                    )
                }
            }
        }
    }
}
