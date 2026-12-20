package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SupportFeedbackDtosTest {
    private val moshi = NetworkModule.provideMoshi()
    private val timestamp = "2026-12-19T10:00:00Z"
    private val receipt = """{"requestId":"A_1-z","status":"SUBMITTED","createdAt":"$timestamp"}"""

    @Test
    fun onlyTrimmedSubjectAndMessageAreSerialized() {
        val dto = SupportRequestCreateDto("\u0085 Help \u00a0", "\u2003Line one\n  Line two  ")
        val json = moshi.adapter(SupportRequestCreateDto::class.java).toJson(dto)
        assertEquals(
            mapOf("subject" to "Help", "message" to "Line one\n  Line two"),
            moshi.adapter(Map::class.java).fromJson(json),
        )
    }

    @Test
    fun limitsCountCodePointsAfterTrimming() {
        val symbol = "🌍"
        val subject = symbol.repeat(120)
        val message = symbol.repeat(2000)
        val dto = SupportRequestCreateDto(" $subject ", "\n$message\t")
        assertEquals(subject, dto.subject)
        assertEquals(message, dto.message)
        assertEquals(symbol, SupportRequestCreateDto(symbol, symbol).message)
        assertThrows(IllegalArgumentException::class.java) { SupportRequestCreateDto(subject + symbol, message) }
        assertThrows(IllegalArgumentException::class.java) { SupportRequestCreateDto(subject, message + symbol) }
    }

    @Test
    fun rejectsBlankFields() {
        for (blank in listOf("", " \n\t", "\u0085\u00a0\u3000")) {
            assertThrows(IllegalArgumentException::class.java) { SupportRequestCreateDto(blank, "x") }
            assertThrows(IllegalArgumentException::class.java) { SupportRequestCreateDto("x", blank) }
        }
    }

    @Test
    fun createdReceiptRequiresExactStatusAndPreservesWireValues() {
        for (id in listOf("A_1-z", "a", "_".repeat(128))) {
            for (time in listOf(timestamp, "2024-02-29T10:00:00.123456+00:00")) {
                val body = receipt.replace("A_1-z", id).replace(timestamp, time)
                assertEquals(
                    SupportRequestOutcome.Submitted(SupportRequestReceiptDto(id, "SUBMITTED", time)),
                    mapSupportRequestOutcome(moshi, 201, body),
                )
            }
        }
    }

    @Test
    fun malformedCreatedResponsesAreUnconfirmed() {
        val malformed = listOf(
            null, "", "{", "{}", "[]", "null", receipt + " trailing",
            receipt.replace("\"A_1-z\"", "123"),
            receipt.replace("SUBMITTED", "submitted"),
            receipt.replace("SUBMITTED", "SUBMITTED "),
        ) + listOf("", "a/b", "é", " a", "a".repeat(129)).map { receipt.replace("A_1-z", it) } +
            listOf("2025-02-29T00:00:00Z", "2026-12-19", "2026-12-19T10:00:00",
                "2026-12-19T25:00:00Z", timestamp + "x").map { receipt.replace(timestamp, it) }
        for (body in malformed) {
            assertEquals(SupportRequestOutcome.Unknown, mapSupportRequestOutcome(moshi, 201, body))
        }
    }

    @Test
    fun onlyDocumentedRejectionsAreDefinitive() {
        assertEquals(SupportRequestOutcome.Invalid, mapSupportRequestOutcome(moshi, 422, null))
        for (code in listOf(401, 403)) {
            assertEquals(SupportRequestOutcome.Denied, mapSupportRequestOutcome(moshi, code, null))
        }
        assertEquals(SupportRequestOutcome.Unknown, mapSupportRequestOutcome(moshi, null, null))
        for (code in listOf(200, 202, 204, 404, 429, 500, 503)) {
            assertEquals(SupportRequestOutcome.Unknown, mapSupportRequestOutcome(moshi, code, receipt))
        }
    }
}
