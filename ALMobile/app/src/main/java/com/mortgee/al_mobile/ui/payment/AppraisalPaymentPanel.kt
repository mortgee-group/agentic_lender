package com.mortgee.al_mobile.ui.payment

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.repository.AppraisalRequestScope
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency

/** Standalone panel; route owns opening/closing the trusted application's owner and provider integration. */
@Composable
internal fun AppraisalPaymentPanel(
    expected: AppraisalRequestScope,
    owner: AppraisalPaymentOwner,
    onCheckout: (CheckoutHandle) -> Unit,
    modifier: Modifier = Modifier,
    checkoutConfigured: Boolean = true,
) {
    val state by owner.state.collectAsStateWithLifecycle()
    AppraisalPaymentPanelContent(
        expected = expected,
        state = state,
        owns = { scope, snapshot -> owner.owns(scope) && owner.state.value == snapshot },
        onRefresh = owner::refresh,
        onInitiate = owner::initiate,
        onVerify = owner::verify,
        onCheckout = onCheckout,
        modifier = modifier,
        checkoutConfigured = checkoutConfigured,
    )
}

/** Render-only, usable in the status screen's eventual scroll container. No secrets reach Compose. */
@Composable
internal fun AppraisalPaymentPanelContent(
    expected: AppraisalRequestScope,
    state: AppraisalPaymentState,
    owns: (AppraisalRequestScope, AppraisalPaymentState) -> Boolean,
    onRefresh: (AppraisalRequestScope) -> Unit,
    onInitiate: (AppraisalRequestScope) -> Unit,
    onVerify: (AppraisalRequestScope) -> Unit,
    onCheckout: (CheckoutHandle) -> Unit,
    modifier: Modifier = Modifier,
    checkoutConfigured: Boolean = true,
    configurationMismatch: Boolean = false,
) {
    val latestConfigured = rememberUpdatedState(checkoutConfigured)
    val latestState = rememberUpdatedState(state)
    val latestOwns = rememberUpdatedState(owns)
    val latestRefresh = rememberUpdatedState(onRefresh)
    val latestInitiate = rememberUpdatedState(onInitiate)
    val latestVerify = rememberUpdatedState(onVerify)
    val latestCheckout = rememberUpdatedState(onCheckout)
    val current = state.scope == expected && owns(expected, state)
    val locale = LocalConfiguration.current.locales[0]
    val money = remember(locale) {
        NumberFormat.getCurrencyInstance(locale).apply {
            currency = Currency.getInstance("EUR")
            minimumFractionDigits = 2
            maximumFractionDigits = 2
        }
    }
    val actionModifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)

    Card(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.appraisal_title), style = MaterialTheme.typography.titleMedium)
            if (!current) {
                PaymentStatusText(stringResource(R.string.appraisal_unavailable))
                return@Column
            }
            Text(stringResource(R.string.appraisal_sandbox), style = MaterialTheme.typography.bodySmall)
            if (!checkoutConfigured) PaymentStatusText(stringResource(
                if (configurationMismatch) R.string.appraisal_config_mismatch else R.string.appraisal_not_configured),
                error = true)
            val cents = state.presentation.amountCents
            if (cents != null) {
                Text(stringResource(R.string.appraisal_amount, money.format(BigDecimal.valueOf(cents, 2))),
                    style = MaterialTheme.typography.titleLarge)
            }
            val unknown = state.notice in setOf(PaymentNotice.UNCONFIRMED, PaymentNotice.DENIED,
                PaymentNotice.NOT_FOUND, PaymentNotice.SERVICE_UNAVAILABLE, PaymentNotice.CONFLICT,
                PaymentNotice.INVALID, PaymentNotice.NOT_SENT)
            val statusLabel = if (unknown) R.string.appraisal_unavailable else when (state.presentation.status) {
                AppraisalStatus.UNAVAILABLE -> R.string.appraisal_unavailable
                AppraisalStatus.UNPAID -> R.string.appraisal_unpaid
                AppraisalStatus.PENDING -> R.string.appraisal_pending
                AppraisalStatus.FAILED -> R.string.appraisal_failed
                AppraisalStatus.PAID -> R.string.appraisal_paid
            }
            PaymentStatusText(stringResource(statusLabel))
            val progress = when (state.phase) {
                PaymentPhase.IDLE -> null
                PaymentPhase.LOADING -> R.string.appraisal_loading
                PaymentPhase.INITIATING -> R.string.appraisal_initiating
                PaymentPhase.VERIFYING -> R.string.appraisal_verifying
                PaymentPhase.CHECKOUT_READY -> R.string.appraisal_checkout_ready
                PaymentPhase.CHECKOUT_OPEN -> R.string.appraisal_checkout_open
            }
            if (progress != null) {
                if (state.phase != PaymentPhase.CHECKOUT_READY) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
                PaymentStatusText(stringResource(progress))
            }
            val notice = when (state.notice) {
                PaymentNotice.NONE -> null
                PaymentNotice.NOT_SENT -> R.string.appraisal_not_sent
                PaymentNotice.UNCONFIRMED -> R.string.appraisal_unconfirmed
                PaymentNotice.DENIED -> R.string.appraisal_denied
                PaymentNotice.INVALID -> R.string.appraisal_invalid
                PaymentNotice.NOT_FOUND -> R.string.appraisal_not_found
                PaymentNotice.CONFLICT -> R.string.appraisal_conflict
                PaymentNotice.SERVICE_UNAVAILABLE -> R.string.appraisal_service_unavailable
                PaymentNotice.VERIFICATION_REQUIRED -> R.string.appraisal_verification_required
                PaymentNotice.CHECKOUT_CANCELLED -> R.string.appraisal_checkout_cancelled
                PaymentNotice.CHECKOUT_FAILED -> R.string.appraisal_checkout_failed
                PaymentNotice.CHECKOUT_EXPIRED -> R.string.appraisal_checkout_expired
            }
            if (notice != null) PaymentStatusText(stringResource(notice), error = unknown)

            val handle = state.checkoutHandle
            if (state.phase == PaymentPhase.CHECKOUT_READY && handle?.scope == expected) {
                Button(
                    modifier = actionModifier,
                    enabled = checkoutConfigured,
                    onClick = {
                        val latest = latestState.value
                        if (latestConfigured.value && latest.scope == expected && latestOwns.value(expected, latest) &&
                            latest.phase == PaymentPhase.CHECKOUT_READY && latest.checkoutHandle == handle
                        ) latestCheckout.value(handle)
                    },
                ) { Text(stringResource(R.string.appraisal_checkout_continue)) }
            } else if (state.presentation.status in setOf(AppraisalStatus.UNPAID, AppraisalStatus.PENDING)) {
                Button(
                    modifier = actionModifier,
                    enabled = checkoutConfigured && state.canInitiate,
                    onClick = {
                        val latest = latestState.value
                        if (latestConfigured.value && latest.scope == expected && latestOwns.value(expected, latest) && latest.canInitiate)
                            latestInitiate.value(expected)
                    },
                ) {
                    Text(stringResource(if (state.presentation.status == AppraisalStatus.PENDING)
                        R.string.appraisal_resume else R.string.appraisal_pay))
                }
            }
            if (state.presentation.needsVerification) {
                OutlinedButton(
                    modifier = actionModifier,
                    enabled = checkoutConfigured && state.canVerify,
                    onClick = {
                        val latest = latestState.value
                        if (latestConfigured.value && latest.scope == expected && latestOwns.value(expected, latest) && latest.canVerify)
                            latestVerify.value(expected)
                    },
                ) { Text(stringResource(R.string.appraisal_verify)) }
            }
            OutlinedButton(
                modifier = actionModifier,
                enabled = state.canRefresh,
                onClick = {
                    val latest = latestState.value
                    if (latest.scope == expected && latestOwns.value(expected, latest) && latest.canRefresh)
                        latestRefresh.value(expected)
                },
            ) { Text(stringResource(R.string.appraisal_refresh)) }
        }
    }
}

@Composable
private fun PaymentStatusText(message: String, error: Boolean = false) {
    Text(
        message,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.bodyMedium,
    )
}
