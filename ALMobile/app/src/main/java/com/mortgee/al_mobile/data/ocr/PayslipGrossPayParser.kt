package com.mortgee.al_mobile.data.ocr

import java.math.BigDecimal

object PayslipGrossPayParser {
    private const val AMOUNT_PATTERN = """(?:[1-9]\d{0,2}(?:,\d{3})+|\d+)\.\d{2}"""
    private const val MONEY_AMOUNT_PATTERN =
        """(?:(?:€\h*|eur\h+)($AMOUNT_PATTERN)|($AMOUNT_PATTERN)(?:\h*(?:eur|€))?)"""

    private class LabelMatchers(labelPattern: String) {
        val ytdRowRegex = Regex(
            """^(?:ytd\h+$labelPattern|$labelPattern\h+ytd)(?::|\h|$)""",
            RegexOption.IGNORE_CASE,
        )
        val currentRowRegex = Regex(
            """^$labelPattern(?:\h*:|\h+)""",
            RegexOption.IGNORE_CASE,
        )
        val currentLineRegex = Regex(
            """^$labelPattern(?:\h*:\h*|\h+)$MONEY_AMOUNT_PATTERN$""",
            RegexOption.IGNORE_CASE,
        )
    }

    private val GROSS_PAY_MATCHERS = LabelMatchers("""gross\h+pay""")
    private val TOTAL_DEDUCTIONS_MATCHERS = LabelMatchers("""total\h+deductions""")

    fun parse(text: String): BigDecimal? = parseLabeledAmount(text, GROSS_PAY_MATCHERS)

    fun parseTotalDeductions(text: String): BigDecimal? =
        parseLabeledAmount(text, TOTAL_DEDUCTIONS_MATCHERS)

    private fun parseLabeledAmount(text: String, matchers: LabelMatchers): BigDecimal? {
        var parsedAmount: BigDecimal? = null

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || matchers.ytdRowRegex.containsMatchIn(line)) {
                continue
            }
            if (!matchers.currentRowRegex.containsMatchIn(line)) {
                continue
            }
            if (parsedAmount != null) {
                return null
            }
            val match = matchers.currentLineRegex.matchEntire(line) ?: return null
            val rawAmount = match.groupValues[1].ifEmpty { match.groupValues[2] }
            val normalizedAmount = rawAmount.replace(",", "")
            parsedAmount = BigDecimal(normalizedAmount)
        }

        return parsedAmount
    }
}
