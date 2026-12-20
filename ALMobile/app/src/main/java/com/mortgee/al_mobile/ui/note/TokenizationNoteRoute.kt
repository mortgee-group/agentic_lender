package com.mortgee.al_mobile.ui.note

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.annotation.MainThread
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.TokenizationStatusApi
import com.mortgee.al_mobile.data.repository.TokenizationReadOutcome
import com.mortgee.al_mobile.data.repository.TokenizationReadScope
import com.mortgee.al_mobile.data.repository.TokenizationStatusRepository
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Retains only a current route binding and live host authorization guard. The host
 * supplies a distinct opaque token for each opened application, not an arbitrary ID. */
internal class TokenizationNoteRouteController(
    val owner: TokenizationNoteOwner,
    val sessions: StateFlow<SessionState>,
    coroutineScope: CoroutineScope,
) {
    private class Binding(
        val scope: TokenizationReadScope,
        val routeToken: Any,
        var authorized: (TokenizationReadScope) -> Boolean,
        var selection: TokenizationNoteSelection? = null,
    )

    private var active: Binding? = null
    private var retiredRouteToken: Any? = null

    init {
        coroutineScope.launch {
            sessions.collect {
                val binding = active
                if (binding != null && !isBorrower(binding.scope)) retire(binding)
            }
        }
    }

    private fun isBorrower(scope: TokenizationReadScope): Boolean {
        val auth = sessions.value as? SessionState.Authenticated ?: return false
        return auth.role == BackendRole.BORROWER && auth.key == scope.session &&
            auth.uid == scope.session.uid && auth.uid.isNotBlank() && scope.session.generation > 0
    }

    private fun current(binding: Binding): Boolean =
        active === binding && isBorrower(binding.scope) && binding.authorized(binding.scope)

    /** Same token after recreation updates the live guard, without a second entry read. */
    @MainThread
    fun enter(scope: TokenizationReadScope, routeToken: Any, authorized: (TokenizationReadScope) -> Boolean) {
        val existing = active
        if (existing != null && existing.scope == scope && existing.routeToken === routeToken) {
            existing.authorized = authorized
            if (!current(existing)) retire(existing)
            return
        }
        // An explicit new route retires the previous data even if the new selection
        // is not authorized. A retired token cannot reopen itself on recreation.
        if (retiredRouteToken === routeToken) return
        existing?.let(::retire)
        if (!isBorrower(scope) || scope.applicationId.isBlank() || !authorized(scope)) {
            retiredRouteToken = routeToken
            return
        }
        val binding = Binding(scope, routeToken, authorized)
        active = binding
        val opened = owner.open(scope) { it == scope && current(binding) }
        if (active === binding) binding.selection = opened
        else opened?.let(owner::close)
    }

    /** Guard changes can invalidate a route but never cause a new automatic read. */
    @MainThread
    fun updateAuthorization(scope: TokenizationReadScope, routeToken: Any, authorized: (TokenizationReadScope) -> Boolean) {
        val binding = active ?: return
        if (binding.scope != scope || binding.routeToken !== routeToken) return
        binding.authorized = authorized
        if (!current(binding)) retire(binding) else owner.recheckSelection()
    }

    @MainThread
    fun owns(expected: TokenizationReadScope, routeToken: Any, selection: TokenizationNoteSelection): Boolean {
        val binding = active ?: return false
        return binding.scope == expected && binding.routeToken === routeToken && binding.selection === selection &&
            selection.scope == expected && current(binding) && owner.owns(selection)
    }

    @MainThread
    fun refresh(expected: TokenizationReadScope, routeToken: Any, selection: TokenizationNoteSelection) {
        if (owns(expected, routeToken, selection)) owner.refresh(selection)
    }

    @MainThread
    fun leave(expected: TokenizationReadScope, routeToken: Any) {
        val binding = active ?: return
        if (binding.scope == expected && binding.routeToken === routeToken) retire(binding)
    }

    private fun retire(binding: Binding) {
        if (active !== binding) return
        active = null
        retiredRouteToken = binding.routeToken
        binding.selection?.let(owner::close) ?: owner.recheckSelection()
    }
}

/** Obtain above the disposable destination in the authenticated parent scope. */
@HiltViewModel
internal class TokenizationNoteRouteViewModel internal constructor(
    sessions: StateFlow<SessionState>,
    read: suspend (TokenizationReadScope, (TokenizationReadScope) -> Boolean) -> TokenizationReadOutcome,
) : ViewModel() {
    @Inject
    constructor(client: ApiClient, seam: PrivateTokenSeam, sessionOwner: SessionOwner) : this(
        sessionOwner.sessionState,
        TokenizationStatusRepository(TokenizationStatusApi.create(client.retrofit), seam, sessionOwner)::read,
    )

    private val owner = TokenizationNoteOwner(sessions, viewModelScope, read)
    val controller = TokenizationNoteRouteController(owner, sessions, viewModelScope)
    val hostSelection = TokenizationNoteStatusSelectionGate()

    init {
        viewModelScope.launch {
            sessions.collect { state ->
                val selection = hostSelection.current.value
                if (selection != null && !state.matchesNoteBorrower(selection.scope.session)) closeSelection(selection)
            }
        }
    }

    @MainThread
    fun closeSelection(selection: TokenizationNoteStatusSelection) {
        if (hostSelection.isCurrent(selection)) {
            controller.leave(selection.scope, selection)
            hostSelection.close(selection)
        }
    }
}

/** Host must pass the currently authorized borrower application and its retained
 * selection token, with a predicate rechecking live list/host authorization. */
@Composable
internal fun TokenizationNoteRoute(
    expected: TokenizationReadScope,
    routeToken: Any,
    isAuthorized: (TokenizationReadScope) -> Boolean,
    viewModel: TokenizationNoteRouteViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TokenizationNoteRouteContent(expected, routeToken, isAuthorized, viewModel.controller, onBack, modifier)
}

@Composable
internal fun TokenizationNoteRouteContent(
    expected: TokenizationReadScope,
    routeToken: Any,
    isAuthorized: (TokenizationReadScope) -> Boolean,
    controller: TokenizationNoteRouteController,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val session by controller.sessions.collectAsStateWithLifecycle()
    val state by controller.owner.state.collectAsStateWithLifecycle()
    val latestAuthorized = rememberUpdatedState(isAuthorized)
    val latestBack = rememberUpdatedState(onBack)
    val borrower = (session as? SessionState.Authenticated)?.let {
        it.role == BackendRole.BORROWER && it.key == expected.session && it.uid == expected.session.uid
    } == true

    LaunchedEffect(expected, routeToken, controller) {
        controller.enter(expected, routeToken) { latestAuthorized.value(it) }
    }
    SideEffect {
        controller.updateAuthorization(expected, routeToken) { latestAuthorized.value(it) }
    }
    DisposableEffect(expected, routeToken, controller) {
        onDispose {
            // Preserve only the in-memory binding over activity configuration recreation.
            if (context.activity()?.isChangingConfigurations != true) controller.leave(expected, routeToken)
        }
    }

    fun exit() {
        controller.leave(expected, routeToken)
        latestBack.value()
    }
    BackHandler { exit() }

    Column(
        modifier = modifier.fillMaxSize().safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = ::exit, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.note_route_back))
        }
        val selection = state.selection
        if (borrower && isAuthorized(expected) && selection != null &&
            controller.owns(expected, routeToken, selection)) {
            Text(stringResource(R.string.note_route_application, expected.applicationId))
            TokenizationNotePanelContent(
                expected = selection,
                state = state,
                owns = { latestAuthorized.value(expected) && controller.owns(expected, routeToken, it) },
                onRefresh = { controller.refresh(expected, routeToken, it) },
            )
        } else {
            Text(stringResource(R.string.note_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.note_unavailable), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
