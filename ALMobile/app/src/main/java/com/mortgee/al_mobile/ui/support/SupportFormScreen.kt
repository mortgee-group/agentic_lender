package com.mortgee.al_mobile.ui.support

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.session.SessionKey

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SupportFormScreen(
    expectedOwner: SessionKey?,
    draft: SupportDraft,
    onEdit: (SupportDraft, String, String) -> Unit,
    onSubmit: (SupportDraft) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.support_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.support_back))
                    }
                },
            )
        },
    ) { padding ->
        key(expectedOwner) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                    .imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (expectedOwner == null || expectedOwner.uid.isBlank() || expectedOwner.generation <= 0 ||
                    expectedOwner != draft.owner || draft.status == SupportStatus.Unavailable
                ) {
                    SupportNotice(R.string.support_unavailable)
                } else if (draft.status is SupportStatus.Submitted) {
                    SupportNotice(R.string.support_submitted)
                } else {
                    SupportFields(draft, onEdit, onSubmit)
                }
            }
        }
    }
}

private fun String.trimmedLength(): Int =
    trim { it.isWhitespace() || it == '\u0085' }.let { it.codePointCount(0, it.length) }

@Composable
private fun SupportFields(
    draft: SupportDraft,
    onEdit: (SupportDraft, String, String) -> Unit,
    onSubmit: (SupportDraft) -> Unit,
) {
    val subjectCount = draft.subject.trimmedLength()
    val messageCount = draft.message.trimmedLength()
    val errors = draft.status as? SupportStatus.FieldErrors
    val validSubject = subjectCount in 1..120 && errors?.subject != true
    val validMessage = messageCount in 1..2000 && errors?.message != true
    Text(stringResource(R.string.support_privacy), style = MaterialTheme.typography.bodyLarge)
    Text(stringResource(R.string.support_count_hint), style = MaterialTheme.typography.bodySmall)
    SupportField(
        value = draft.subject,
        label = stringResource(R.string.support_subject),
        count = subjectCount,
        limit = 120,
        enabled = !draft.locked,
        singleLine = true,
        problem = if (!validSubject && (draft.subject.isNotEmpty() || errors?.subject == true)) {
            stringResource(R.string.support_subject_error)
        } else null,
        onChange = { onEdit(draft, it, draft.message) },
    )
    SupportField(
        value = draft.message,
        label = stringResource(R.string.support_message),
        count = messageCount,
        limit = 2000,
        enabled = !draft.locked,
        singleLine = false,
        problem = if (!validMessage && (draft.message.isNotEmpty() || errors?.message == true)) {
            stringResource(R.string.support_message_error)
        } else null,
        onChange = { onEdit(draft, draft.subject, it) },
    )
    when (draft.status) {
        SupportStatus.Unknown -> SupportNotice(R.string.support_unknown)
        SupportStatus.Denied -> SupportNotice(R.string.support_denied)
        SupportStatus.Invalid -> SupportNotice(R.string.support_invalid)
        SupportStatus.NotSent -> SupportNotice(R.string.support_not_sent)
        else -> Unit
    }
    if (draft.status != SupportStatus.Unknown) {
        val canSubmit = draft.status == SupportStatus.Editing || draft.status == SupportStatus.NotSent
        Button(
            onClick = { onSubmit(draft) },
            enabled = canSubmit && validSubject && validMessage,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            val label = if (draft.status == SupportStatus.Sending) R.string.support_sending else R.string.support_submit
            Text(stringResource(label), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

@Composable
private fun SupportNotice(@StringRes resource: Int) {
    Text(
        stringResource(resource),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun SupportField(
    value: String,
    label: String,
    count: Int,
    limit: Int,
    enabled: Boolean,
    singleLine: Boolean,
    problem: String?,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(label) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 4,
        maxLines = if (singleLine) 1 else 8,
        keyboardOptions = KeyboardOptions(imeAction = if (singleLine) ImeAction.Next else ImeAction.Default),
        isError = problem != null,
        supportingText = {
            Column {
                if (problem != null) Text(problem)
                Text(stringResource(R.string.support_count, count, limit))
            }
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
            if (problem != null) error(problem)
        },
    )
}
