package com.mortgee.al_mobile.data.ocr

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PayslipPayFrequencyTest {

    @Test
    fun parsesAllSupportedFrequenciesCaseInsensitivelyWithHorizontalWhitespace() {
        assertEquals(
            PayslipPayFrequency.WEEKLY,
            PayslipPayFrequency.parse("Pay Frequency: Weekly"),
        )
        assertEquals(
            PayslipPayFrequency.FORTNIGHTLY,
            PayslipPayFrequency.parse("  pay frequency : \t FORTNIGHTLY  "),
        )
        assertEquals(
            PayslipPayFrequency.FOUR_WEEKLY,
            PayslipPayFrequency.parse("PAY FREQUENCY: Four-weekly"),
        )
        assertEquals(
            PayslipPayFrequency.FOUR_WEEKLY,
            PayslipPayFrequency.parse("\tPay Frequency: Four weekly\t"),
        )
        assertEquals(
            PayslipPayFrequency.MONTHLY,
            PayslipPayFrequency.parse("Pay Frequency:Monthly"),
        )
    }

    @Test
    fun parsesExplicitFrequencyWithinSyntheticPayslip() {
        val syntheticPayslip = """
            Synthetic Employer Ltd
            Pay Date: 14/03/2026
            Pay Period: 01/03/2026 - 14/03/2026
            Pay Frequency: Fortnightly
            Gross Pay: €800.00
            Total Deductions: €120.00
            Net Pay: €680.00
        """.trimIndent()

        assertEquals(
            PayslipPayFrequency.FORTNIGHTLY,
            PayslipPayFrequency.parse(syntheticPayslip),
        )
    }

    @Test
    fun ignoresGenericDatesPeriodRangesPayrollCountAmountsAndEmployer() {
        val noExplicitFrequency = """
            Weekly Payroll Services Ltd
            Pay Date: 14/03/2026
            Pay Period: 01/03/2026 - 14/03/2026
            Period 6 of 26
            Pay Period: Monthly
            Frequency: Weekly
            Payment Frequency: Fortnightly
            Gross Pay: €800.00
            YTD Gross Pay: €4,800.00
            Total Deductions: €120.00
            Net Pay: €680.00
        """.trimIndent()

        assertNull(PayslipPayFrequency.parse(noExplicitFrequency))
        assertNull(PayslipPayFrequency.parse(""))
        assertNull(PayslipPayFrequency.parse("   \n\t  "))
        assertNull(PayslipPayFrequency.parse("Pay Frequency:\nMonthly"))
        assertNull(PayslipPayFrequency.parse("Pay Frequency Monthly"))
    }

    @Test
    fun returnsNullForDuplicateOrUnknownFrequencyLabels() {
        val duplicateAgreeing = """
            Pay Frequency: Monthly
            Pay Frequency: Monthly
        """.trimIndent()

        val duplicateDisagreeing = """
            Pay Frequency: Weekly
            Pay Frequency: Monthly
        """.trimIndent()

        val validThenUnknown = """
            Pay Frequency: Fortnightly
            Pay Frequency: Bi-weekly
        """.trimIndent()

        val unknownThenValid = """
            Pay Frequency:
            Pay Frequency: Fortnightly
        """.trimIndent()

        assertNull(PayslipPayFrequency.parse(duplicateAgreeing))
        assertNull(PayslipPayFrequency.parse(duplicateDisagreeing))
        assertNull(PayslipPayFrequency.parse(validThenUnknown))
        assertNull(PayslipPayFrequency.parse(unknownThenValid))

        val unsupportedLines = listOf(
            "Pay Frequency:",
            "Pay Frequency: Bi-weekly",
            "Pay Frequency: Semi-monthly",
            "Pay Frequency: Quarterly",
            "Pay Frequency: Annual",
            "Pay Frequency: Yearly",
            "Pay Frequency: 4-weekly",
            "Pay Frequency: Fourweekly",
            "Pay Frequency: Monthly (12)",
            "Notes: Pay Frequency: Monthly",
        )

        for (line in unsupportedLines) {
            assertNull("Expected null for: $line", PayslipPayFrequency.parse(line))
        }
    }

    @Test
    fun computesExactAnnualGrossEstimateForExplicitPaymentsPerYear() {
        assertEquals(52, PayslipPayFrequency.WEEKLY.paymentsPerYear)
        assertEquals(26, PayslipPayFrequency.FORTNIGHTLY.paymentsPerYear)
        assertEquals(13, PayslipPayFrequency.FOUR_WEEKLY.paymentsPerYear)
        assertEquals(12, PayslipPayFrequency.MONTHLY.paymentsPerYear)

        assertEquals(
            BigDecimal("20800.00"),
            annualGrossEstimate(BigDecimal("800.00"), PayslipPayFrequency.FORTNIGHTLY),
        )
        assertEquals(
            BigDecimal("26000.00"),
            annualGrossEstimate(BigDecimal("500.00"), PayslipPayFrequency.WEEKLY),
        )
        assertEquals(
            BigDecimal("20800.00"),
            annualGrossEstimate(BigDecimal("1600.00"), PayslipPayFrequency.FOUR_WEEKLY),
        )
        assertEquals(
            BigDecimal("30481.20"),
            annualGrossEstimate(BigDecimal("2540.10"), PayslipPayFrequency.MONTHLY),
        )
    }
}
