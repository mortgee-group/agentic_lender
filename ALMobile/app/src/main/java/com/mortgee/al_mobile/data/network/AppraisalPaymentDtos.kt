package com.mortgee.al_mobile.data.network

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import java.io.IOException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import okio.Buffer

internal enum class AppraisalPaymentOperation { STATUS, INITIATE, VERIFY }

internal data class AppraisalPaymentSnapshot(
    val applicationId: String,
    val status: String,
    val amountCents: Long,
    val currency: String,
    val paymentId: String?,
    val paidAt: String?,
)

/** Call-local, sandbox-only details; never put in persistent or observable UI state. */
internal class SandboxCheckoutDetails internal constructor(
    val paymentId: String,
    val clientSecret: String,
    val publishableKey: String,
) {
    override fun toString(): String = "SandboxCheckoutDetails(redacted)"

    /** Must be bound to the explicitly approved shared sandbox publishable key. */
    fun matchesSandbox(approvedKey: String): Boolean =
        publishableKey == approvedKey && sandboxKeyPattern.matches(publishableKey) &&
            paymentIdPattern.matches(paymentId) && clientSecret.startsWith("${paymentId}_secret_") &&
            secretSuffixPattern.matches(clientSecret.removePrefix("${paymentId}_secret_"))
}

internal sealed interface AppraisalPaymentOutcome {
    data class Accepted(
        val snapshot: AppraisalPaymentSnapshot,
        val checkout: SandboxCheckoutDetails?,
    ) : AppraisalPaymentOutcome
    data class Http(val code: Int) : AppraisalPaymentOutcome
    data object Unconfirmed : AppraisalPaymentOutcome
}

internal val appraisalApplicationIdPattern = Regex("[A-Za-z0-9_-]{1,128}")
private val paymentIdPattern = Regex("pi_[A-Za-z0-9]{1,128}")
private val sandboxKeyPattern = Regex("pk_test_[A-Za-z0-9_]{1,512}")
private val secretSuffixPattern = Regex("[A-Za-z0-9_]{1,512}")
private val timestampPattern = Regex("""([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:[.][0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})""")

private fun validTimestamp(value: String): Boolean {
    val match = timestampPattern.matchEntire(value) ?: return false
    val normalized = match.groupValues[1] + match.groupValues[2]
    val position = ParsePosition(0)
    val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { isLenient = false }
    return parser.parse(normalized, position) != null && position.index == normalized.length
}

private fun JsonReader.nullableString(): String? = when (peek()) {
    JsonReader.Token.NULL -> nextNull<String>()
    JsonReader.Token.STRING -> nextString()
    else -> throw JsonDataException("Invalid payment field")
}

private fun parseAppraisalPayment(
    applicationId: String,
    operation: AppraisalPaymentOperation,
    body: String,
): AppraisalPaymentOutcome.Accepted? {
    try {
        JsonReader.of(Buffer().writeUtf8(body)).use { reader ->
            reader.beginObject()
            var id: String? = null
            var status: String? = null
            var cents: Long? = null
            var currency: String? = null
            var paymentId: String? = null
            var paidAt: String? = null
            var secret: String? = null
            var key: String? = null
            val seen = mutableSetOf<String>()
            while (reader.hasNext()) {
                val name = reader.nextName()
                if (!seen.add(name)) return null
                when (name) {
                    "applicationId" -> id = reader.nullableString()
                    "appraisalPaymentStatus" -> status = reader.nullableString()
                    "appraisalFeeAmountCents" -> {
                        if (reader.peek() != JsonReader.Token.NUMBER) return null
                        val raw = reader.nextString()
                        if (!raw.matches(Regex("[1-9][0-9]{0,18}"))) return null
                        cents = raw.toLongOrNull() ?: return null
                    }
                    "currency" -> currency = reader.nullableString()
                    "appraisalPaymentId" -> paymentId = reader.nullableString()
                    "appraisalPaidAt" -> paidAt = reader.nullableString()
                    "clientSecret" -> secret = reader.nullableString()
                    "publishableKey" -> key = reader.nullableString()
                    else -> return null
                }
            }
            reader.endObject()
            if (reader.peek() != JsonReader.Token.END_DOCUMENT || !appraisalApplicationIdPattern.matches(applicationId) ||
                id != applicationId || status !in setOf("UNPAID", "PENDING", "FAILED", "PAID") ||
                cents == null || cents < 50 || currency != "eur" ||
                (paymentId != null && !paymentIdPattern.matches(paymentId)) ||
                (paidAt != null && !validTimestamp(paidAt))) return null
            if (status == "PAID" && (paymentId == null || paidAt == null)) return null
            if (status != "PAID" && paidAt != null) return null
            if ((secret != null || key != null) &&
                (operation != AppraisalPaymentOperation.INITIATE || status != "PENDING")) return null
            if (key != null && !sandboxKeyPattern.matches(key)) return null
            if (secret != null) {
                val prefix = "${paymentId ?: return null}_secret_"
                if (!secret.startsWith(prefix) ||
                    !secretSuffixPattern.matches(secret.removePrefix(prefix))) return null
            }
            // Core permits omitted key. Without a verified separately configured matching
            // key there is no payable checkout; discard secrets instead of exposing them.
            val checkout = if (secret != null && key != null) SandboxCheckoutDetails(paymentId ?: return null, secret, key) else null
            return AppraisalPaymentOutcome.Accepted(
                AppraisalPaymentSnapshot(applicationId, status ?: return null, cents, currency, paymentId, paidAt),
                checkout,
            )
        }
    } catch (_: IOException) {
        return null
    } catch (_: JsonDataException) {
        return null
    }
}

/** Only an exact authenticated Core 200 response may update status; callers verify owner
 * and request ordering before publishing. HTTP error bodies are never exposed. */
internal fun classifyAppraisalPayment(
    applicationId: String,
    operation: AppraisalPaymentOperation,
    code: Int?,
    responseJson: String?,
): AppraisalPaymentOutcome = when (code) {
    200 -> responseJson?.let { parseAppraisalPayment(applicationId, operation, it) }
        ?: AppraisalPaymentOutcome.Unconfirmed
    null -> AppraisalPaymentOutcome.Unconfirmed
    else -> AppraisalPaymentOutcome.Http(code)
}
