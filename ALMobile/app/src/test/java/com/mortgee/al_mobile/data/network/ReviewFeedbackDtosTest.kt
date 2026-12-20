package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import org.junit.Assert.*
import org.junit.Test

class ReviewFeedbackDtosTest {
    private val request = ReviewFeedbackRequest.fromDraft(5, "  Great  ")!!
    private val validReceipt = """{"reviewId":"review_1","rating":5,"createdAt":"2026-12-19T10:00:00Z"}"""
    private val moshi = NetworkModule.provideMoshi()

    @Test fun requestExactJsonAndOptionalComment() {
        val adapter = moshi.adapter(ReviewFeedbackRequest::class.java)
        val map = moshi.adapter(Map::class.java)
        assertEquals(mapOf("rating" to 5.0, "comment" to "Great"), map.fromJson(adapter.toJson(request)))
        val blank = ReviewFeedbackRequest.fromDraft(1, " \u0085\t")!!
        assertEquals(mapOf("rating" to 1.0), map.fromJson(adapter.toJson(blank)))
    }

    @Test fun strictRatingAndUnicodeLength() {
        assertNull(ReviewFeedbackRequest.fromDraft(0, null))
        assertNull(ReviewFeedbackRequest.fromDraft(6, null))
        val comment = "😀".repeat(1000)
        assertEquals(comment, ReviewFeedbackRequest.fromDraft(4, " $comment ")?.comment)
        assertNull(ReviewFeedbackRequest.fromDraft(4, comment + "😀"))
    }

    @Test fun onlyExact201ReceiptConfirms() {
        assertEquals(ReviewFeedbackOutcome.Confirmed(
            ReviewFeedbackReceipt("review_1", 5, "2026-12-19T10:00:00Z")),
            classifyReviewFeedbackResponse(request, 201, validReceipt))
        assertEquals(ReviewFeedbackOutcome.Unconfirmed, classifyReviewFeedbackResponse(request, 200, validReceipt))
    }

    @Test fun malformedOrMismatchedReceiptCannotConfirm() {
        val invalid = listOf(
            validReceipt.replace("\"rating\":5", "\"rating\":\"5\""),
            validReceipt.replace("\"rating\":5", "\"rating\":5.0"),
            validReceipt.replace("\"rating\":5", "\"rating\":true"),
            validReceipt.replace("\"rating\":5", "\"rating\":4"),
            validReceipt.replace("\"rating\":5", "\"rating\":5,\"rating\":5"),
            validReceipt.replace("review_1", "invalid/id"),
            validReceipt.replace("review_1", ""),
            validReceipt.replace("2026-12-19", "2026-02-31"),
            validReceipt.replace("10:00:00Z", "10:00:00"),
            validReceipt.dropLast(1),
            validReceipt + "{}",
            """{"rating":5,"createdAt":"2026-12-19T10:00:00Z"}""",
        )
        invalid.forEach { assertEquals(ReviewFeedbackOutcome.Unconfirmed,
            classifyReviewFeedbackResponse(request, 201, it)) }
    }

    @Test fun explicitDenialValidationAndUnknownDelivery() {
        for (status in listOf(401, 403)) assertEquals(ReviewFeedbackOutcome.Denied,
            classifyReviewFeedbackResponse(request, status, null))
        assertEquals(ReviewFeedbackOutcome.Validation, classifyReviewFeedbackResponse(request, 422, null))
        for (status in listOf(null, 503, 502, 404, 409, 201)) assertEquals(ReviewFeedbackOutcome.Unconfirmed,
            classifyReviewFeedbackResponse(request, status, null))
    }
}

