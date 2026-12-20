package com.mortgee.al_mobile.ui.valuation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.repository.ApiPropertyValuationRepository
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

private val BLANK_UNAUTHENTICATED_STATE = PropertyValuationUiState(
    owner = null,
    status = PropertyValuationStatus.Unauthenticated,
)

@HiltViewModel
class PropertyValuationViewModel @Inject constructor(
    private val sessionOwner: SessionOwner,
    private val repository: ApiPropertyValuationRepository,
) : ViewModel() {

    val sessions: StateFlow<SessionState> = sessionOwner.sessionState

    fun createController(scope: CoroutineScope): PropertyValuationController =
        PropertyValuationController(scope, sessionOwner, repository)
}

@Composable
fun PropertyValuationRoute(
    expectedOwner: SessionKey,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PropertyValuationViewModel = hiltViewModel(),
) {
    val scope = rememberCoroutineScope()
    val controller = remember(viewModel, expectedOwner) {
        viewModel.createController(scope)
    }

    DisposableEffect(controller) {
        onDispose {
            controller.close()
        }
    }

    PropertyValuationRouteContent(
        expectedOwner = expectedOwner,
        sessions = viewModel.sessions,
        controller = controller,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
internal fun PropertyValuationRouteContent(
    expectedOwner: SessionKey,
    sessions: StateFlow<SessionState>,
    controller: PropertyValuationController,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sessionState by sessions.collectAsStateWithLifecycle()
    val controllerState by controller.state.collectAsStateWithLifecycle()

    var showDiscardDialog by remember(expectedOwner, controller) { mutableStateOf(false) }
    var hasExited by remember(expectedOwner, controller) { mutableStateOf(false) }

    val isExpectedSession = isExpectedBorrowerSession(sessionState, expectedOwner)
    val liveVisibleState = controller.visibleState()
    val isOwnerMatched = isExpectedSession &&
        liveVisibleState.owner == expectedOwner &&
        (controllerState.owner == null || controllerState.owner == expectedOwner)

    val displayState = if (isOwnerMatched) {
        liveVisibleState
    } else {
        BLANK_UNAUTHENTICATED_STATE
    }

    LaunchedEffect(isOwnerMatched, expectedOwner, controller) {
        if (!isOwnerMatched) {
            showDiscardDialog = false
        }
    }

    val exitRoute: () -> Unit = {
        if (!hasExited) {
            hasExited = true
            showDiscardDialog = false
            controller.close()
            onBack()
        }
    }

    val handleBack: () -> Unit = {
        if (!hasExited) {
            val currentSession = sessions.value
            val currentVisible = controller.visibleState()
            val ownerStillExpected = isExpectedBorrowerSession(currentSession, expectedOwner) &&
                currentVisible.owner == expectedOwner
            val shouldConfirmDiscard = ownerStillExpected && (
                currentVisible.form != BLANK_UNAUTHENTICATED_STATE.form ||
                    currentVisible.status is PropertyValuationStatus.Loading
                )
            if (shouldConfirmDiscard) {
                showDiscardDialog = true
            } else {
                exitRoute()
            }
        }
    }

    BackHandler(enabled = !hasExited, onBack = handleBack)

    PropertyValuationScreen(
        state = displayState,
        onEdit = { owner, field, value ->
            if (owner == expectedOwner) {
                controller.edit(expectedOwner, field, value)
            }
        },
        onEstimate = { owner ->
            if (owner == expectedOwner) {
                controller.submit(expectedOwner)
            }
        },
        onRetry = { owner ->
            if (owner == expectedOwner) {
                controller.retry(expectedOwner)
            }
        },
        onBack = handleBack,
        modifier = modifier,
    )

    if (showDiscardDialog && isOwnerMatched && !hasExited) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = {
                Text(text = stringResource(R.string.property_valuation_discard_title))
            },
            text = {
                Text(text = stringResource(R.string.property_valuation_discard_message))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (isExpectedBorrowerSession(sessions.value, expectedOwner) &&
                            controller.visibleState().owner == expectedOwner
                        ) exitRoute() else showDiscardDialog = false
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.property_valuation_discard_leave))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDiscardDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.property_valuation_discard_stay))
                }
            },
        )
    }
}

private fun isExpectedBorrowerSession(
    sessionState: SessionState,
    expectedOwner: SessionKey,
): Boolean {
    if (expectedOwner.uid.isBlank() || expectedOwner.generation <= 0L) {
        return false
    }
    val authenticated = sessionState as? SessionState.Authenticated ?: return false
    return authenticated.role == BackendRole.BORROWER &&
        authenticated.uid == authenticated.key.uid &&
        authenticated.key.generation > 0L &&
        authenticated.key == expectedOwner
}
