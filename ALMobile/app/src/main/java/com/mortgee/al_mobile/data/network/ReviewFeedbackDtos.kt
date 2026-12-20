package com.mortgee.al_mobile.data.network

import com.squareup.moshi.JsonClass
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import okio.Buffer
import java.io.IOException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale

private fun reviewTrim(value: String): String = value.trim {
    it.isWhitespace() || it == '\u0085'
}

@JsonClass(generateAdapter = false)
internal data class ReviewFeedbackRequest(
    val rating: Int,
    val comment: String?,
) {
    init {
        require(rating in 1..5)
        require(comment == null || (comment == reviewTrim(comment) &&
            comment.codePointCount(0, comment.length) in 1..1000))
    }

    companion object {
        fun fromDraft(rating: Int, comment: String?): ReviewFeedbackRequest? {
            val trimmed = comment?.let(::reviewTrim)?.takeIf { it.isNotEmpty() }
            if (rating !in 1..5 || (trimmed != null && trimmed.codePointCount(0, trimmed.length) > 1000)) return null
            return ReviewFeedbackRequest(rating, trimmed)
        }
    }
}

internal data class ReviewFeedbackReceipt(val reviewId: String, val rating: Int, val createdAt: String)

internal sealed interface ReviewFeedbackOutcome {
    data class Confirmed(val receipt: ReviewFeedbackReceipt) : ReviewFeedbackOutcome
    data object Validation : ReviewFeedbackOutcome
    data object Denied : ReviewFeedbackOutcome
    data object Unconfirmed : ReviewFeedbackOutcome
}

private val reviewIdPattern = Regex("[A-Za-z0-9_-]{1,128}")
private val timestampPattern = Regex("""([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:[.][0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})""")

private fun validReviewTimestamp(value: String): Boolean {
    val match = timestampPattern.matchEntire(value) ?: return false
    val normalized = match.groupValues[1] + match.groupValues[2]
    val position = ParsePosition(0)
    val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { isLenient = false }
    return parser.parse(normalized, position) != null && position.index == normalized.length
}

private fun parseReviewReceipt(json: String, request: ReviewFeedbackRequest): ReviewFeedbackReceipt? {
    try {
        JsonReader.of(Buffer().writeUtf8(json)).use { reader ->
            if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) return null
            reader.beginObject()
            var id: String? = null
            var rating: Int? = null
            var time: String? = null
            val seen = mutableSetOf<String>()
            while (reader.hasNext()) {
                val name = reader.nextName()
                if (!seen.add(name)) return null
                when (name) {
                    "reviewId" -> {
                        if (reader.peek() != JsonReader.Token.STRING) return null
                        id = reader.nextString().takeIf(reviewIdPattern::matches) ?: return null
                    }
                    "rating" -> {
                        if (reader.peek() != JsonReader.Token.NUMBER) return null
                        val raw = reader.nextString()
                        if (raw.length != 1 || raw[0] !in '1'..'5') return null
                        rating = raw.toInt()
                    }
                    "createdAt" -> {
                        if (reader.peek() != JsonReader.Token.STRING) return null
                        time = reader.nextString().takeIf(::validReviewTimestamp) ?: return null
                    }
                    else -> return null
                }
            }
            reader.endObject()
            if (reader.peek() != JsonReader.Token.END_DOCUMENT || rating != request.rating) return null
            return ReviewFeedbackReceipt(id ?: return null, rating ?: return null, time ?: return null)
        }
    } catch (_: IOException) {
        return null
    } catch (_: JsonDataException) {
        return null
    }
}

/** Only an exact 201 receipt can signal confirmation. Caller must retain draft otherwise,
 * and never automatically replay an ambiguous POST (even after 503). */
internal fun classifyReviewFeedbackResponse(
    request: ReviewFeedbackRequest,
    status: Int?,
    responseJson: String?,
): ReviewFeedbackOutcome = when (status) {
    201 -> responseJson?.let { parseReviewReceipt(it, request) }
        ?.let { ReviewFeedbackOutcome.Confirmed(it) } ?: ReviewFeedbackOutcome.Unconfirmed
    422 -> ReviewFeedbackOutcome.Validation
    401, 403 -> ReviewFeedbackOutcome.Denied
    else -> ReviewFeedbackOutcome.Unconfirmed
}

