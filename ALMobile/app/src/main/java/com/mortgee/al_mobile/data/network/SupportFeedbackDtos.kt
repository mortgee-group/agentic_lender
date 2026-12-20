package com.mortgee.al_mobile.data.network

import com.squareup.moshi.JsonClass
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

@JsonClass(generateAdapter = false)
class SupportRequestCreateDto(subject: String, message: String) {
    val subject = subject.validatedText(120)
    val message = message.validatedText(2000)
}

private fun String.validatedText(limit: Int): String =
    trim { it.isWhitespace() || it == '\u0085' }.also {
        require(it.codePointCount(0, it.length) in 1..limit)
    }

@JsonClass(generateAdapter = false)
data class SupportRequestReceiptDto(
    val requestId: String,
    val status: String,
    val createdAt: String,
)

sealed interface SupportRequestOutcome {
    data class Submitted(val receipt: SupportRequestReceiptDto) : SupportRequestOutcome
    data object Invalid : SupportRequestOutcome
    data object Denied : SupportRequestOutcome
    data object Unknown : SupportRequestOutcome
}

private val requestIdPattern = Regex("[A-Za-z0-9_-]{1,128}")
private val timestampPattern = Regex(
    """([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:\.[0-9]{1,9})?(Z|[+-](?:0[0-9]|1[0-7]):[0-5][0-9]|[+-]18:00)""",
)

private fun validTimestamp(text: String): Boolean {
    val parts = timestampPattern.matchEntire(text) ?: return false
    // API 24. Validate the calendar and offset without rounding fractional seconds.
    val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { isLenient = false }
    return parser.parse(parts.groupValues[1] + parts.groupValues[2], java.text.ParsePosition(0)) != null
}

/** Null HTTP status means transport loss. Submission confirms record creation only. */
fun mapSupportRequestOutcome(moshi: Moshi, httpStatus: Int?, body: String?): SupportRequestOutcome {
    when (httpStatus) {
        422 -> return SupportRequestOutcome.Invalid
        401, 403 -> return SupportRequestOutcome.Denied
        201 -> if (body == null) return SupportRequestOutcome.Unknown
        else -> return SupportRequestOutcome.Unknown
    }

    // Decode raw values first so Moshi cannot coerce a numeric ID into a valid string.
    val fields = try {
        moshi.adapter(Map::class.java).fromJson(body)
    } catch (_: JsonDataException) {
        null
    } catch (_: IOException) {
        null
    } ?: return SupportRequestOutcome.Unknown
    val id = fields["requestId"] as? String ?: return SupportRequestOutcome.Unknown
    val status = fields["status"] as? String ?: return SupportRequestOutcome.Unknown
    val createdAt = fields["createdAt"] as? String ?: return SupportRequestOutcome.Unknown
    if (!requestIdPattern.matches(id) || status != "SUBMITTED" || !validTimestamp(createdAt)) {
        return SupportRequestOutcome.Unknown
    }
    return SupportRequestOutcome.Submitted(SupportRequestReceiptDto(id, status, createdAt))
}
