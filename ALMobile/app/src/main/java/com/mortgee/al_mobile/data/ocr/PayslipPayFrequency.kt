package com.mortgee.al_mobile.data.ocr

import java.math.BigDecimal

enum class PayslipPayFrequency(val paymentsPerYear: Int) {
    WEEKLY(52),
    FORTNIGHTLY(26),
    FOUR_WEEKLY(13),
    MONTHLY(12),
    ;

    companion object {
        private val PAY_FREQUENCY_LINE_REGEX = Regex(
            """^\h*pay\h+frequency\h*:\h*(.*?)\h*$""",
            RegexOption.IGNORE_CASE,
        )
        private val FOUR_WEEKLY_REGEX = Regex(
            """^four(?:-|\h+)weekly$""",
            RegexOption.IGNORE_CASE,
        )

        fun parse(text: String): PayslipPayFrequency? {
            var parsed: PayslipPayFrequency? = null

            for (rawLine in text.lineSequence()) {
                val match = PAY_FREQUENCY_LINE_REGEX.matchEntire(rawLine) ?: continue
                if (parsed != null) {
                    return null
                }
                val value = match.groupValues[1]
                parsed = parseValue(value) ?: return null
            }

            return parsed
        }

        private fun parseValue(value: String): PayslipPayFrequency? = when {
            value.equals("weekly", ignoreCase = true) -> WEEKLY
            value.equals("fortnightly", ignoreCase = true) -> FORTNIGHTLY
            FOUR_WEEKLY_REGEX.matches(value) -> FOUR_WEEKLY
            value.equals("monthly", ignoreCase = true) -> MONTHLY
            else -> null
        }
    }
}

/**
 * Estimates annual gross income via exact [BigDecimal] multiplication of [periodGross] by
 * [frequency.paymentsPerYear]. Callers must present the result as an estimate and let the
 * borrower review and edit it; never annualize deductions.
 */
fun annualGrossEstimate(
    periodGross: BigDecimal,
    frequency: PayslipPayFrequency,
): BigDecimal = periodGross.multiply(BigDecimal.valueOf(frequency.paymentsPerYear.toLong()))
