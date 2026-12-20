package com.mortgee.al_mobile.ui.payment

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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.BuildConfig
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.AppraisalPaymentApi
import com.mortgee.al_mobile.data.network.AppraisalPaymentOperation
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.repository.AppraisalPaymentRepository
import com.mortgee.al_mobile.data.repository.AppraisalRepositoryOutcome
import com.mortgee.al_mobile.data.repository.AppraisalRequestScope
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.stripe.android.paymentsheet.PaymentSheet
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Retains only an opaque callback handle, never the secret or a provider result.
 * The current route selection and immutable callback binding survive UI recomposition. */
internal class AppraisalPaymentRouteController(
    val owner: AppraisalPaymentOwner,
    val sessions: StateFlow<SessionState>,
    coroutineScope: CoroutineScope,
    approvedSandboxKey: String?,
    private val abandonProvider: (CheckoutHandle) -> Unit,
) {
    private val approvedKey = approvedSandboxKey?.takeIf { it.matches(Regex("pk_test_[A-Za-z0-9_]{1,512}")) }
    private val _configurationMismatch = MutableStateFlow(false)
    val configurationMismatch: StateFlow<Boolean> = _configurationMismatch.asStateFlow()
    val checkoutConfigured: Boolean get() = approvedKey != null && !_configurationMismatch.value
    private var selected: AppraisalRequestScope? = null
    private var launchRequested: CheckoutHandle? = null
    private val _binding = MutableStateFlow<CheckoutHandle?>(null)
    val binding: StateFlow<CheckoutHandle?> = _binding.asStateFlow()

    init {
        coroutineScope.launch {
            sessions.collect {
                val current = selected
                if (current != null && !isBorrower(current)) close(current)
            }
        }
    }

    private fun isBorrower(expected: AppraisalRequestScope): Boolean {
        val auth = sessions.value as? SessionState.Authenticated ?: return false
        return auth.key == expected.session && auth.uid == expected.session.uid && auth.role == BackendRole.BORROWER
    }

    @MainThread
    fun owns(expected: AppraisalRequestScope): Boolean =
        selected == expected && isBorrower(expected) && owner.owns(expected)

    @MainThread
    fun open(expected: AppraisalRequestScope) {
        if (!isBorrower(expected)) return
        if (owns(expected)) return // configuration recreation is not a new route selection
        selected?.let(::close)
        selected = expected
        owner.open(expected)
    }

    @MainThread
    fun close(expected: AppraisalRequestScope) {
        if (selected != expected) return
        selected = null
        launchRequested = null
        val old = _binding.value
        old?.let(abandonProvider)
        owner.close(expected)
        // Retire the old registration only after clearing the old owner. A synchronous
        // observer opening another route from the binding change cannot be cleared here.
        if (_binding.value == old) _binding.value = null
    }

    @MainThread
    fun refresh(expected: AppraisalRequestScope) {
        if (owns(expected)) owner.refresh(expected)
    }

    @MainThread
    fun initiate(expected: AppraisalRequestScope) {
        if (checkoutConfigured && owns(expected)) owner.initiate(expected)
    }

    @MainThread
    fun verify(expected: AppraisalRequestScope) {
        if (checkoutConfigured && owns(expected)) owner.verify(expected)
    }

    /** Explicit button press queues one registration for this exact opaque handle. */
    @MainThread
    fun requestCheckout(handle: CheckoutHandle) {
        val state = owner.state.value
        if (!checkoutConfigured || !owns(handle.scope) || _binding.value != null ||
            state.phase != PaymentPhase.CHECKOUT_READY || state.checkoutHandle != handle) return
        launchRequested = handle
        _binding.value = handle
    }

    /** Called after the keyed SDK callback is registered. On recreation never launch again. */
    @MainThread
    fun presentOnce(handle: CheckoutHandle, launch: (String) -> SandboxLaunchOutcome) {
        val key = approvedKey ?: return
        if (!checkoutConfigured || _binding.value != handle || launchRequested != handle || !owns(handle.scope)) return
        launchRequested = null
        val outcome = launch(key)
        if (_binding.value != handle) return
        when (outcome) {
            SandboxLaunchOutcome.LAUNCHED -> Unit
            SandboxLaunchOutcome.NOT_LAUNCHED -> _binding.value = null
            SandboxLaunchOutcome.CONFIGURATION_MISMATCH -> {
                _configurationMismatch.value = true
                _binding.value = null
            }
            SandboxLaunchOutcome.VERIFY_REQUIRED -> {
                _binding.value = null
                verify(handle.scope)
            }
        }
    }

    /** The caller supplies the original callback handle captured by its keyed registration. */
    @MainThread
    fun onResult(handle: CheckoutHandle, complete: () -> Boolean) {
        if (_binding.value != handle || launchRequested != null) return
        _binding.value = null
        if (complete() && owns(handle.scope)) verify(handle.scope)
    }
}

@HiltViewModel
internal class AppraisalPaymentRouteViewModel internal constructor(
    sessions: StateFlow<SessionState>,
    execute: suspend (AppraisalRequestScope, AppraisalPaymentOperation, (AppraisalRequestScope) -> Boolean) -> AppraisalRepositoryOutcome,
    approvedSandboxKey: String?,
) : ViewModel() {
    @Inject
    constructor(apiClient: ApiClient, seam: PrivateTokenSeam, sessionOwner: SessionOwner) : this(
        sessionOwner.sessionState,
        AppraisalPaymentRepository(AppraisalPaymentApi.create(apiClient.retrofit), seam, sessionOwner)::execute,
        BuildConfig.APPRAISAL_SANDBOX_PUBLISHABLE_KEY,
    )

    private val owner = AppraisalPaymentOwner(sessions, viewModelScope, execute)
    val stripe = StripeSandboxPaymentSheet(owner)
    val controller = AppraisalPaymentRouteController(
        owner, sessions, viewModelScope, approvedSandboxKey, stripe::abandon,
    )
    val selection = AppraisalStatusSelectionGate()

    init {
        viewModelScope.launch {
            sessions.collect { state ->
                val active = selection.current.value
                if (active != null && !state.matchesAppraisalBorrower(active.scope.session)) {
                    closeSelection(active)
                }
            }
        }
    }

    @MainThread
    fun closeSelection(active: AppraisalStatusSelection) {
        if (selection.isCurrent(active)) {
            controller.close(active.scope)
            selection.close(active)
        }
    }
}

/** Parent must supply the authenticated borrower and selected application from trusted
 * application history, plus a view model scoped above this disposable destination. */
@Composable
internal fun AppraisalPaymentRoute(
    expected: AppraisalRequestScope,
    viewModel: AppraisalPaymentRouteViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    isSelectionCurrent: () -> Boolean = { true },
) {
    AppraisalPaymentRouteContent(expected, viewModel.controller, onBack, modifier, isSelectionCurrent) { handle ->
        val context = LocalContext.current
        // New registration identity per original handle; never read the latest selection here.
        key(handle) {
            val sheet = PaymentSheet.Builder { result ->
                if (isSelectionCurrent()) {
                    viewModel.controller.onResult(handle) { viewModel.stripe.onResult(handle, result) }
                }
            }.build()
            LaunchedEffect(handle) {
                if (isSelectionCurrent()) {
                    viewModel.controller.presentOnce(handle) { approvedKey ->
                        viewModel.stripe.launch(context, sheet, handle, approvedKey)
                    }
                }
            }
        }
    }
}

/** UI and activity-result registration seam permit synthetic Compose tests without Stripe. */
@Composable
internal fun AppraisalPaymentRouteContent(
    expected: AppraisalRequestScope,
    controller: AppraisalPaymentRouteController,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    isSelectionCurrent: () -> Boolean = { true },
    checkoutRegistration: @Composable (CheckoutHandle) -> Unit = {},
) {
    val context = LocalContext.current
    val session by controller.sessions.collectAsStateWithLifecycle()
    val state by controller.owner.state.collectAsStateWithLifecycle()
    val registration by controller.binding.collectAsStateWithLifecycle()
    val mismatch by controller.configurationMismatch.collectAsStateWithLifecycle()
    val configured = controller.checkoutConfigured && !mismatch
    val latestBack = rememberUpdatedState(onBack)
    val latestSelection = rememberUpdatedState(isSelectionCurrent)
    val authenticated = (session as? SessionState.Authenticated)?.let {
        it.key == expected.session && it.uid == expected.session.uid && it.role == BackendRole.BORROWER
    } == true

    LaunchedEffect(expected, controller, authenticated) {
        if (authenticated && latestSelection.value()) controller.open(expected)
        else if (latestSelection.value()) controller.close(expected)
    }
    DisposableEffect(expected, controller) {
        onDispose {
            // Keep the opaque activity-result registration across configuration recreation.
            // Back, ordinary route disposal and account/application changes retire it.
            if (context.activity()?.isChangingConfigurations != true && latestSelection.value())
                controller.close(expected)
        }
    }
    fun exit() {
        if (!latestSelection.value()) return
        controller.close(expected)
        latestBack.value()
    }
    BackHandler { exit() }

    Column(
        modifier = modifier.fillMaxSize().safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = ::exit, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.appraisal_route_back))
        }
        if (authenticated && isSelectionCurrent() && controller.owns(expected)) {
            Text(stringResource(R.string.appraisal_route_application, expected.applicationId))
        }
        AppraisalPaymentPanelContent(
            expected = expected,
            state = state,
            owns = { scope, snapshot -> authenticated && latestSelection.value() &&
                controller.owns(scope) && controller.owner.state.value == snapshot },
            onRefresh = controller::refresh,
            onInitiate = controller::initiate,
            onVerify = controller::verify,
            onCheckout = controller::requestCheckout,
            checkoutConfigured = configured,
            configurationMismatch = mismatch,
        )
    }

    if (authenticated && isSelectionCurrent() && configured && registration?.scope == expected) {
        registration?.let { checkoutRegistration(it) }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
