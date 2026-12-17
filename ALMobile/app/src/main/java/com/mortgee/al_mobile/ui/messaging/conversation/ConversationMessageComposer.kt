package com.mortgee.al_mobile.ui.messaging.conversation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

const val CONVERSATION_MESSAGE_MIN_LENGTH = 1
const val CONVERSATION_MESSAGE_MAX_LENGTH = 2000

private const val NEXT_LINE_CODE_POINT = 0x0085

@Immutable
enum class ConversationMessageComposerStatus {
    Ready,
    Sending,
    Unconfirmed,
    Unavailable,
}

@Immutable
sealed interface ConversationMessageValidation {
    val normalizedCodePointCount: Int

    @Immutable
    data object Blank : ConversationMessageValidation {
        override val normalizedCodePointCount: Int = 0
    }

    @Immutable
    data class Valid(
        val normalizedBody: String,
        override val normalizedCodePointCount: Int,
    ) : ConversationMessageValidation

    @Immutable
    data class TooLong(
        override val normalizedCodePointCount: Int,
    ) : ConversationMessageValidation
}

@Immutable
data class ConversationMessageComposerLabels(
    val messageLabel: String,
    val sendActionLabel: String,
    val sendingActionLabel: String,
    val refreshActionLabel: String,
    val blankSupportingText: String,
    val readySupportingText: String,
    val sendingSupportingText: String,
    val unconfirmedSupportingText: String,
    val unavailableSupportingText: String,
    val formatTooLongSupportingText: (codePointCount: Int, maxCodePoints: Int) -> String,
    val formatCodePointCount: (codePointCount: Int, maxCodePoints: Int) -> String,
)

internal fun isPythonWhitespaceCodePoint(codePoint: Int): Boolean =
    Character.isWhitespace(codePoint) ||
        Character.isSpaceChar(codePoint) ||
        codePoint == NEXT_LINE_CODE_POINT

internal fun stripConversationMessage(rawDraft: String): String {
    var start = 0
    var end = rawDraft.length
    while (start < end) {
        val codePoint = rawDraft.codePointAt(start)
        if (!isPythonWhitespaceCodePoint(codePoint)) break
        start += Character.charCount(codePoint)
    }
    while (end > start) {
        val codePoint = rawDraft.codePointBefore(end)
        if (!isPythonWhitespaceCodePoint(codePoint)) break
        end -= Character.charCount(codePoint)
    }
    return rawDraft.substring(start, end)
}

fun validateConversationMessageDraft(rawDraft: String): ConversationMessageValidation {
    val normalized = stripConversationMessage(rawDraft)
    if (normalized.isEmpty()) {
        return ConversationMessageValidation.Blank
    }
    val codePointCount = normalized.codePointCount(0, normalized.length)
    return if (codePointCount > CONVERSATION_MESSAGE_MAX_LENGTH) {
        ConversationMessageValidation.TooLong(normalizedCodePointCount = codePointCount)
    } else {
        ConversationMessageValidation.Valid(
            normalizedBody = normalized,
            normalizedCodePointCount = codePointCount,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConversationMessageComposer(
    draft: String,
    status: ConversationMessageComposerStatus,
    labels: ConversationMessageComposerLabels,
    onDraftChange: (String) -> Unit,
    onSend: (String) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val validation = validateConversationMessageDraft(draft)
    val isReady = status == ConversationMessageComposerStatus.Ready
    val canSend = isReady && validation is ConversationMessageValidation.Valid
    val isTooLongInReady = isReady && validation is ConversationMessageValidation.TooLong

    val supportingMessage = when (status) {
        ConversationMessageComposerStatus.Ready -> when (validation) {
            ConversationMessageValidation.Blank -> labels.blankSupportingText
            is ConversationMessageValidation.Valid -> labels.readySupportingText
            is ConversationMessageValidation.TooLong -> labels.formatTooLongSupportingText(
                validation.normalizedCodePointCount,
                CONVERSATION_MESSAGE_MAX_LENGTH,
            )
        }

        ConversationMessageComposerStatus.Sending -> labels.sendingSupportingText
        ConversationMessageComposerStatus.Unconfirmed -> labels.unconfirmedSupportingText
        ConversationMessageComposerStatus.Unavailable -> labels.unavailableSupportingText
    }

    val countText = labels.formatCodePointCount(
        validation.normalizedCodePointCount,
        CONVERSATION_MESSAGE_MAX_LENGTH,
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { updatedDraft ->
                    if (status == ConversationMessageComposerStatus.Ready) {
                        onDraftChange(updatedDraft)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                enabled = isReady,
                isError = isTooLongInReady,
                minLines = 1,
                maxLines = 6,
                label = {
                    Text(
                        text = labels.messageLabel,
                        softWrap = true,
                    )
                },
                supportingText = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = supportingMessage,
                            softWrap = true,
                        )
                        Text(
                            text = countText,
                            style = MaterialTheme.typography.labelSmall,
                            softWrap = true,
                        )
                    }
                },
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (status) {
                    ConversationMessageComposerStatus.Unconfirmed -> {
                        FilledTonalButton(
                            onClick = {
                                if (status == ConversationMessageComposerStatus.Unconfirmed) {
                                    onRefresh()
                                }
                            },
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Text(
                                text = labels.refreshActionLabel,
                                softWrap = true,
                            )
                        }
                    }

                    ConversationMessageComposerStatus.Sending -> {
                        Button(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = labels.sendingActionLabel,
                                softWrap = true,
                            )
                        }
                    }

                    ConversationMessageComposerStatus.Ready,
                    ConversationMessageComposerStatus.Unavailable,
                    -> {
                        Button(
                            onClick = {
                                if (
                                    status == ConversationMessageComposerStatus.Ready &&
                                    validation is ConversationMessageValidation.Valid
                                ) {
                                    onSend(validation.normalizedBody)
                                }
                            },
                            enabled = canSend,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Text(
                                text = labels.sendActionLabel,
                                softWrap = true,
                            )
                        }
                    }
                }
            }
        }
    }
}
