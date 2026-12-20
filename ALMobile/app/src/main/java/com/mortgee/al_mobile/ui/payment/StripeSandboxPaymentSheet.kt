package com.mortgee.al_mobile.ui.payment

import android.content.Context
import androidx.annotation.MainThread
import com.mortgee.al_mobile.data.network.SandboxCheckoutDetails
import com.stripe.android.PaymentConfiguration
import com.stripe.android.paymentsheet.PaymentSheet
import com.stripe.android.paymentsheet.PaymentSheetResult

internal enum class SandboxLaunchOutcome { LAUNCHED, NOT_LAUNCHED, VERIFY_REQUIRED, CONFIGURATION_MISMATCH }

/** One provider sheet at a time. Route must bind the actual activity-result callback
 * to the handle used for that sheet (never to the latest selected application).
 * A stale callback cannot release a newer reservation. No secrets retained here. */
internal class SandboxCheckoutGate(private val owner: AppraisalPaymentOwner) {
    private var inFlight: CheckoutHandle? = null

    @MainThread
    fun launch(
        handle: CheckoutHandle,
        approvedSandboxKey: String?,
        present: (SandboxCheckoutDetails) -> Unit,
    ): SandboxLaunchOutcome {
        if (inFlight != null || approvedSandboxKey == null ||
            !approvedSandboxKey.matches(Regex("pk_test_[A-Za-z0-9_]{1,512}")) ||
            !owner.owns(handle.scope)) return SandboxLaunchOutcome.NOT_LAUNCHED
        inFlight = handle
        val details = owner.takeCheckout(handle)
        if (details == null) {
            if (inFlight == handle) inFlight = null
            return SandboxLaunchOutcome.NOT_LAUNCHED
        }
        if (!details.matchesSandbox(approvedSandboxKey)) {
            // The Core key is only available after initiation. Do not initialize Stripe
            // or request verification for this mismatch; retire the lease and lock mutations.
            complete(handle, CheckoutReturn.FAILED)
            return SandboxLaunchOutcome.CONFIGURATION_MISMATCH
        }
        return try {
            if (!owner.owns(handle.scope) || inFlight != handle) SandboxLaunchOutcome.NOT_LAUNCHED
            else {
                present(details)
                SandboxLaunchOutcome.LAUNCHED
            }
        } catch (_: RuntimeException) {
            // Do not log Stripe exceptions; they may contain request context.
            if (complete(handle, CheckoutReturn.FAILED)) SandboxLaunchOutcome.VERIFY_REQUIRED
            else SandboxLaunchOutcome.NOT_LAUNCHED
        }
    }

    /** Route disposal retires only this registration; any late callback is ignored. */
    @MainThread
    fun abandon(handle: CheckoutHandle) {
        if (inFlight == handle) inFlight = null
    }

    /** True means the caller may explicitly request one Core verification. */
    @MainThread
    fun complete(handle: CheckoutHandle, returned: CheckoutReturn): Boolean {
        if (inFlight != handle) return false
        inFlight = null
        return owner.onCheckoutReturned(handle, returned)
    }
}

/** Real pinned Stripe SDK boundary, not mounted by this card. No saved customer, wallet,
 * delayed payment methods or real keys. SDK configuration receives only a public test key;
 * the client secret is passed directly to Stripe's PaymentSheet, never stored by the app. */
internal class StripeSandboxPaymentSheet(owner: AppraisalPaymentOwner) {
    private val gate = SandboxCheckoutGate(owner)

    @MainThread
    fun launch(
        context: Context,
        sheet: PaymentSheet,
        handle: CheckoutHandle,
        approvedSandboxKey: String?,
    ): SandboxLaunchOutcome = gate.launch(handle, approvedSandboxKey) { details ->
        PaymentConfiguration.init(context.applicationContext, details.publishableKey)
        val configuration = PaymentSheet.Configuration.Builder("Agentic Lender (Sandbox)")
            .allowsDelayedPaymentMethods(false)
            .allowsPaymentMethodsRequiringShippingAddress(false)
            .link(PaymentSheet.LinkConfiguration.Builder()
                .display(PaymentSheet.LinkConfiguration.Display.Never).build())
            .build()
        sheet.presentWithPaymentIntent(details.clientSecret, configuration)
    }

    @MainThread
    fun abandon(handle: CheckoutHandle) = gate.abandon(handle)

    @MainThread
    fun onResult(handle: CheckoutHandle, result: PaymentSheetResult): Boolean = gate.complete(handle,
        when (result) {
            is PaymentSheetResult.Completed -> CheckoutReturn.COMPLETED
            is PaymentSheetResult.Canceled -> CheckoutReturn.CANCELLED
            is PaymentSheetResult.Failed -> CheckoutReturn.FAILED
        },
    )
}
