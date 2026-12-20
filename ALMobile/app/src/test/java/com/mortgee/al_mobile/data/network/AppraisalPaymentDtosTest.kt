package com.mortgee.al_mobile.data.network

import org.junit.Assert.*
import org.junit.Test

class AppraisalPaymentDtosTest {
    private val app = "synthetic-app-001"
    private val quote = """{"applicationId":"$app","appraisalPaymentStatus":"UNPAID","appraisalFeeAmountCents":1375,"currency":"eur","appraisalPaymentId":null,"appraisalPaidAt":null}"""
    private val pending = quote.replace("UNPAID", "PENDING").replace("PaymentId\":null", "PaymentId\":\"pi_example\"")
    private val payable = pending.dropLast(1) + ""","clientSecret":"pi_example_secret_synthetic","publishableKey":"pk_test_synthetic"}"""
    private val paid = pending.replace("PENDING", "PAID").replace("PaidAt\":null","PaidAt\":\"2026-12-20T12:00:00Z\"")
    private fun parse(json: String, operation: AppraisalPaymentOperation = AppraisalPaymentOperation.STATUS) =
        classifyAppraisalPayment(app, operation, 200, json)
    private fun accepted(json: String, operation: AppraisalPaymentOperation = AppraisalPaymentOperation.STATUS) =
        parse(json, operation) as AppraisalPaymentOutcome.Accepted

    @Test fun unpaidQuoteUsesExactCoreCents() {
        val result = accepted(quote)
        assertEquals(1375L, result.snapshot.amountCents)
        assertEquals("UNPAID", result.snapshot.status)
        assertNull(result.checkout)
    }

    @Test fun initiationOnlyAllowsCompleteMatchingSandboxCheckout() {
        val result = accepted(payable, AppraisalPaymentOperation.INITIATE)
        assertEquals("pi_example_secret_synthetic", result.checkout?.clientSecret)
        assertEquals("pk_test_synthetic", result.checkout?.publishableKey)
        assertFalse(result.toString().contains("secret_synthetic"))
        assertFalse(result.toString().contains("pk_test_synthetic"))
        assertNull(accepted(pending, AppraisalPaymentOperation.INITIATE).checkout)
        assertNull(accepted(payable.replace(",\"publishableKey\":\"pk_test_synthetic\"", ""),
            AppraisalPaymentOperation.INITIATE).checkout)
        assertEquals(AppraisalPaymentOutcome.Unconfirmed, parse(payable))
        assertEquals(AppraisalPaymentOutcome.Unconfirmed, parse(payable, AppraisalPaymentOperation.VERIFY))
        for (invalid in listOf(payable.replace("pk_test_", "pk_live_"),
            payable.replace("pi_example_secret_", "pi_other_secret_"))) {
            assertEquals(AppraisalPaymentOutcome.Unconfirmed, parse(invalid, AppraisalPaymentOperation.INITIATE))
        }
    }

    @Test fun paidRequiresAuthoritativeCompleteReceipt() {
        for (operation in AppraisalPaymentOperation.entries) {
            assertEquals("PAID", accepted(paid, operation).snapshot.status)
            assertNull(accepted(paid, operation).checkout)
        }
        for (invalid in listOf(paid.replace("pi_example", ""), paid.replace("2026-12-20", "2026-02-30"),
            paid.replace("PAID", "OTHER"), paid.replace(app, "another-app"))) {
            assertEquals(AppraisalPaymentOutcome.Unconfirmed, parse(invalid))
        }
    }

    @Test fun malformedWireTypesAndMismatchedApplicationFailClosed() {
        for (invalid in listOf(quote.replace("1375", "\"1375\""), quote.replace("1375", "1375.0"),
            quote.replace("1375", "0"), quote.replace("1375", "49"), quote.replace("eur", "USD"),
            quote.replace(app, "other-app"), quote.dropLast(1) + ""","currency":"eur"}""",
            quote + "{}", quote.dropLast(1))) {
            assertEquals(AppraisalPaymentOutcome.Unconfirmed, parse(invalid))
        }
    }

    @Test fun errorAndMissingResponseNeverConfirmPayment() {
        for (code in listOf(201, 401, 403, 404, 409, 422, 502, 503)) {
            assertEquals(AppraisalPaymentOutcome.Http(code),
                classifyAppraisalPayment(app, AppraisalPaymentOperation.VERIFY, code, paid))
        }
        assertEquals(AppraisalPaymentOutcome.Unconfirmed,
            classifyAppraisalPayment(app, AppraisalPaymentOperation.VERIFY, null, null))
    }
}
