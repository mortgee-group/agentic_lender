package com.mortgee.al_mobile.ui.payment

import com.mortgee.al_mobile.data.session.SessionKey

internal data class PaymentScope(val session: SessionKey, val applicationId: String)
internal enum class PaymentResponseSource { CORE_STATUS, CORE_INITIATION, CORE_VERIFICATION }
internal enum class AppraisalStatus { UNAVAILABLE, UNPAID, PENDING, FAILED, PAID }

// Adapter supplies only whether complete, matching sandbox checkout details were validated.
// No client secret, card details, or provider callback is part of the presentation state.
internal data class AppraisalPaymentEvidence(
    val scope: PaymentScope,
    val applicationId: String,
    val source: PaymentResponseSource,
    val status: String?,
    val amountCents: Long?,
    val currency: String?,
    val paymentId: String? = null,
    val paidAt: String? = null,
    val hasValidCheckoutDetails: Boolean = false,
)

internal data class AppraisalPaymentPresentation(
    val status: AppraisalStatus,
    val amountCents: Long? = null,
    val mayInitiate: Boolean = false,
    val mayPresentCheckout: Boolean = false,
    val needsVerification: Boolean = false,
)

/** Maps only an authenticated, current Core response. Caller must check same-scope
 * async ordering before publishing; no transport, persistence, or SDK action here. */
internal fun presentAppraisalPayment(
    active: PaymentScope?,
    evidence: AppraisalPaymentEvidence?,
): AppraisalPaymentPresentation {
    val unavailable = AppraisalPaymentPresentation(AppraisalStatus.UNAVAILABLE)
    if (active == null || evidence == null || active != evidence.scope ||
        active.applicationId.isBlank() || evidence.applicationId != active.applicationId
    ) return unavailable
    val cents = evidence.amountCents?.takeIf { it > 0 } ?: return unavailable
    if (evidence.currency != "eur") return unavailable
    val hasIntent = !evidence.paymentId.isNullOrBlank()
    return when (evidence.status) {
        "UNPAID" -> AppraisalPaymentPresentation(AppraisalStatus.UNPAID, cents, mayInitiate = true)
        "PENDING" -> AppraisalPaymentPresentation(
            AppraisalStatus.PENDING,
            cents,
            mayPresentCheckout = evidence.source == PaymentResponseSource.CORE_INITIATION &&
                hasIntent && evidence.hasValidCheckoutDetails,
            needsVerification = true,
        )
        "FAILED" -> AppraisalPaymentPresentation(AppraisalStatus.FAILED, cents, needsVerification = true)
        "PAID" -> if (hasIntent && !evidence.paidAt.isNullOrBlank()) {
            AppraisalPaymentPresentation(AppraisalStatus.PAID, cents)
        } else unavailable
        else -> unavailable
    }
}

/** A provider sheet result requests Core verification, never settlement. */
internal fun afterAppraisalCheckoutReturn(
    active: PaymentScope?,
    checkout: PaymentScope,
): Boolean = active != null && active == checkout
