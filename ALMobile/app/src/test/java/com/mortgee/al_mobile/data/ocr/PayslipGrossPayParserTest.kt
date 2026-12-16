package com.mortgee.al_mobile.data.ocr

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PayslipGrossPayParserTest {

    @Test
    fun parsesFormattedEuroCurrentGrossPay() {
        assertEquals(
            BigDecimal("2540.10"),
            PayslipGrossPayParser.parse("Gross Pay: €2,540.10"),
        )
        assertEquals(
            BigDecimal("2540.10"),
            PayslipGrossPayParser.parse("  Gross Pay : €2,540.10  "),
        )
        assertEquals(
            BigDecimal("2540.10"),
            PayslipGrossPayParser.parse("Gross Pay:€2,540.10"),
        )
        assertEquals(
            BigDecimal("1234567.89"),
            PayslipGrossPayParser.parse("GROSS PAY\t€1,234,567.89"),
        )
    }

    @Test
    fun parsesLowercaseGrossPayAlongsideUnrelatedAndYtdLines() {
        val syntheticPayslip = """
            Synthetic Employer Ltd
            Pay Period: Monthly
            YTD Gross Pay: €12,800.00
            Gross Pay YTD: €12,800.00
              gross pay 800.00
            Income Tax: €100.00
            Net Pay: €700.00
        """.trimIndent()

        assertEquals(
            BigDecimal("800.00"),
            PayslipGrossPayParser.parse(syntheticPayslip),
        )
    }

    @Test
    fun returnsNullWhenOnlyYtdNetOrUnlabelledAmountsExist() {
        val ytdAndNetOnly = """
            Synthetic Employer Ltd
            Gross Pay YTD: €30,481.20
            YTD Gross Pay: €30,481.20
            Net Pay: €1,980.45
            €2,540.10
        """.trimIndent()

        assertNull(PayslipGrossPayParser.parse(ytdAndNetOnly))
        assertNull(PayslipGrossPayParser.parse(""))
        assertNull(PayslipGrossPayParser.parse("   \n\t  "))
        assertNull(PayslipGrossPayParser.parse("Gross Pay\n€2,540.10"))
    }

    @Test
    fun returnsNullForDuplicateCurrentGrossPayLabelsEvenIfOneIsMalformed() {
        val duplicateValid = """
            Gross Pay: €2,540.10
            Gross Pay: €2,600.00
        """.trimIndent()

        val validThenMalformed = """
            Gross Pay: €2,540.10
            Gross Pay: not-an-amount
        """.trimIndent()

        val malformedThenValid = """
            Gross Pay:
            Gross Pay: €2,540.10
        """.trimIndent()

        val validThenNegative = """
            Gross Pay: €2,540.10
            Gross Pay -100.00
        """.trimIndent()

        assertNull(PayslipGrossPayParser.parse(duplicateValid))
        assertNull(PayslipGrossPayParser.parse(validThenMalformed))
        assertNull(PayslipGrossPayParser.parse(malformedThenValid))
        assertNull(PayslipGrossPayParser.parse(validThenNegative))
    }

    @Test
    fun rejectsMalformedCurrentGrossPayContainingYtdWhileIgnoringExplicitYtdLabels() {
        val validThenColonBadYtd = """
            Gross Pay: 800.00
            Gross Pay: bad YTD
        """.trimIndent()

        val validThenSpacedBadYtd = """
            Gross Pay: 800.00
            Gross Pay bad YTD
        """.trimIndent()

        val validWithExplicitYtdLabels = """
            YTD Gross Pay
            YTD Gross Pay: €12,800.00
            Gross Pay YTD €12,800.00
            Gross Pay YTD: €12,800.00
            Gross Pay: 800.00
        """.trimIndent()

        assertNull(PayslipGrossPayParser.parse(validThenColonBadYtd))
        assertNull(PayslipGrossPayParser.parse(validThenSpacedBadYtd))
        assertEquals(
            BigDecimal("800.00"),
            PayslipGrossPayParser.parse(validWithExplicitYtdLabels),
        )
    }

    @Test
    fun returnsNullForInvalidGroupingCentsSignOrMalformedLines() {
        val invalidLines = listOf(
            "Gross Pay:",
            "Gross Pay: €",
            "Gross Pay: €1,23.45",
            "Gross Pay: €1234,567.89",
            "Gross Pay: €1,,000.00",
            "Gross Pay: €0,500.00",
            "Gross Pay: €,500.00",
            "Gross Pay: €2,540.1",
            "Gross Pay: €2,540.100",
            "Gross Pay: €2,540",
            "Gross Pay: €2,540.",
            "Gross Pay: €.50",
            "Gross Pay: €2.540,10",
            "Gross Pay: -2540.10",
            "Gross Pay: €-2540.10",
            "Gross Pay: -€2540.10",
            "Gross Pay: +2540.10",
            "Gross Pay: $2,540.10",
            "Gross Pay: €2,540.10 monthly",
        )

        for (line in invalidLines) {
            assertNull("Expected null for: $line", PayslipGrossPayParser.parse(line))
        }
    }

    @Test
    fun parsesTotalDeductionsAlongsideValidGrossPayAndZero() {
        val syntheticPayslip = """
            Synthetic Employer Ltd
            Pay Period: Monthly
            YTD Gross Pay: €12,800.00
            YTD Total Deductions: €3,200.00
            Total Deductions YTD: €3,200.00
            Gross Pay: €2,540.10
            Income Tax: €310.00
            PRSI: €90.25
            Total Deductions: €400.25
            Net Pay: €2,139.85
        """.trimIndent()

        assertEquals(
            BigDecimal("2540.10"),
            PayslipGrossPayParser.parse(syntheticPayslip),
        )
        assertEquals(
            BigDecimal("400.25"),
            PayslipGrossPayParser.parseTotalDeductions(syntheticPayslip),
        )
        assertEquals(
            BigDecimal("1234.56"),
            PayslipGrossPayParser.parseTotalDeductions("  Total Deductions : €1,234.56  "),
        )
        assertEquals(
            BigDecimal("400.25"),
            PayslipGrossPayParser.parseTotalDeductions("total deductions\t400.25"),
        )
        assertEquals(
            BigDecimal("0.00"),
            PayslipGrossPayParser.parseTotalDeductions("Total Deductions: €0.00"),
        )
        assertEquals(
            BigDecimal("0.00"),
            PayslipGrossPayParser.parseTotalDeductions("TOTAL DEDUCTIONS 0.00"),
        )
    }

    @Test
    fun returnsNullForTotalDeductionsWhenOnlyYtdTaxLinesOrUnlabelledAmountsExist() {
        val ytdAndTaxOnly = """
            Synthetic Employer Ltd
            Gross Pay: €2,540.10
            Total Deductions YTD: €4,803.00
            YTD Total Deductions: €4,803.00
            Income Tax: €310.00
            USC: €90.25
            Net Pay: €2,139.85
            €400.25
        """.trimIndent()

        assertNull(PayslipGrossPayParser.parseTotalDeductions(ytdAndTaxOnly))
        assertNull(PayslipGrossPayParser.parseTotalDeductions(""))
        assertNull(PayslipGrossPayParser.parseTotalDeductions("   \n\t  "))
        assertNull(PayslipGrossPayParser.parseTotalDeductions("Total Deductions\n€400.25"))
    }

    @Test
    fun rejectsDuplicateOrMalformedCurrentTotalDeductionsIncludingMalformedYtdSuffix() {
        val validThenColonBadYtd = """
            Total Deductions: 400.25
            Total Deductions: bad YTD
        """.trimIndent()

        val validThenSpacedBadYtd = """
            Total Deductions: 400.25
            Total Deductions bad YTD
        """.trimIndent()

        val duplicateValid = """
            Total Deductions: €400.25
            Total Deductions: €410.00
        """.trimIndent()

        val malformedThenValid = """
            Total Deductions:
            Total Deductions: €400.25
        """.trimIndent()

        val validWithExplicitYtdLabels = """
            YTD Total Deductions
            YTD Total Deductions: €4,803.00
            Total Deductions YTD €4,803.00
            Total Deductions YTD: €4,803.00
            Total Deductions: 400.25
        """.trimIndent()

        assertNull(PayslipGrossPayParser.parseTotalDeductions(validThenColonBadYtd))
        assertNull(PayslipGrossPayParser.parseTotalDeductions(validThenSpacedBadYtd))
        assertNull(PayslipGrossPayParser.parseTotalDeductions(duplicateValid))
        assertNull(PayslipGrossPayParser.parseTotalDeductions(malformedThenValid))
        assertEquals(
            BigDecimal("400.25"),
            PayslipGrossPayParser.parseTotalDeductions(validWithExplicitYtdLabels),
        )
    }

    @Test
    fun returnsNullForInvalidTotalDeductionsAmounts() {
        val invalidLines = listOf(
            "Total Deductions:",
            "Total Deductions: €",
            "Total Deductions: €1,23.45",
            "Total Deductions: €400.2",
            "Total Deductions: -400.25",
            "Total Deductions: $400.25",
            "Total Deductions: €400.25 monthly",
        )

        for (line in invalidLines) {
            assertNull("Expected null for: $line", PayslipGrossPayParser.parseTotalDeductions(line))
        }
    }

    @Test
    fun parsesEurAndTrailingEuroVariantsForGrossPayAndTotalDeductions() {
        val syntheticPayslip = """
            Synthetic Employer Ltd
            Pay Period: Monthly
            YTD Gross Pay: 51,006.00 EUR
            Gross Pay YTD: 51,006.00 EUR
            YTD Total Deductions: 10,203.00 EUR
            Total Deductions YTD: 10,203.00 EUR
            Gross Pay: 4250.50 EUR
            Total Deductions: 850.25 EUR
            Net Pay: 3400.25 EUR
        """.trimIndent()

        assertEquals(
            BigDecimal("4250.50"),
            PayslipGrossPayParser.parse(syntheticPayslip),
        )
        assertEquals(
            BigDecimal("850.25"),
            PayslipGrossPayParser.parseTotalDeductions(syntheticPayslip),
        )

        val validGrossPayCases = listOf(
            "Gross Pay: 4250.50 EUR" to BigDecimal("4250.50"),
            "Gross Pay: 4,250.50 EUR" to BigDecimal("4250.50"),
            "Gross Pay: 4250.50EUR" to BigDecimal("4250.50"),
            "Gross Pay: 4250.50 eur" to BigDecimal("4250.50"),
            "Gross Pay: 4250.50eur" to BigDecimal("4250.50"),
            "Gross Pay: 4250.50\tEur" to BigDecimal("4250.50"),
            "Gross Pay: EUR 4250.50" to BigDecimal("4250.50"),
            "Gross Pay: eur\t4,250.50" to BigDecimal("4250.50"),
            "Gross Pay: Eur 4250.50" to BigDecimal("4250.50"),
            "Gross Pay: € 2,540.10" to BigDecimal("2540.10"),
            "Gross Pay: 2,540.10€" to BigDecimal("2540.10"),
            "Gross Pay: 2,540.10 €" to BigDecimal("2540.10"),
            "Gross Pay: 2,540.10\t€" to BigDecimal("2540.10"),
        )

        for ((line, expected) in validGrossPayCases) {
            assertEquals("Expected $expected for: $line", expected, PayslipGrossPayParser.parse(line))
        }

        val validDeductionsCases = listOf(
            "Total Deductions: 850.25 EUR" to BigDecimal("850.25"),
            "Total Deductions: 850.25EUR" to BigDecimal("850.25"),
            "Total Deductions: 850.25 eur" to BigDecimal("850.25"),
            "Total Deductions: 850.25eur" to BigDecimal("850.25"),
            "Total Deductions: EUR 850.25" to BigDecimal("850.25"),
            "Total Deductions: eur\t1,850.25" to BigDecimal("1850.25"),
            "Total Deductions: € 850.25" to BigDecimal("850.25"),
            "Total Deductions: 850.25€" to BigDecimal("850.25"),
            "Total Deductions: 850.25 €" to BigDecimal("850.25"),
        )

        for ((line, expected) in validDeductionsCases) {
            assertEquals(
                "Expected $expected for: $line",
                expected,
                PayslipGrossPayParser.parseTotalDeductions(line),
            )
        }
    }

    @Test
    fun rejectsUnsupportedEurFormsMalformedGroupingCentsAndMixedOrForeignMarkers() {
        val invalidGrossPayLines = listOf(
            "Gross Pay: EUR4250.50",
            "Gross Pay: eur4,250.50",
            "Gross Pay:EUR4250.50",
            "Gross Pay: 1,23.45 EUR",
            "Gross Pay: 1234,567.89 EUR",
            "Gross Pay: 4250.5 EUR",
            "Gross Pay: 4250.500 EUR",
            "Gross Pay: 4250 EUR",
            "Gross Pay: 4250. EUR",
            "Gross Pay: .50 EUR",
            "Gross Pay: 4.250,50 EUR",
            "Gross Pay: EUR 4250.5",
            "Gross Pay: EUR 1,23.45",
            "Gross Pay: -4250.50 EUR",
            "Gross Pay: EUR -4250.50",
            "Gross Pay: €4250.50 EUR",
            "Gross Pay: € 4250.50 €",
            "Gross Pay: EUR 4250.50 EUR",
            "Gross Pay: EUR 4250.50 €",
            "Gross Pay: €€4250.50",
            "Gross Pay: € EUR 4250.50",
            "Gross Pay: EUR €4250.50",
            "Gross Pay: EUR EUR 4250.50",
            "Gross Pay: 4250.50 EUR EUR",
            "Gross Pay: 4250.50 € €",
            "Gross Pay: 4250.50 EUR €",
            "Gross Pay: 4250.50 € EUR",
            "Gross Pay: 4250.50€EUR",
            "Gross Pay: EUR",
            "Gross Pay: 4250.50 USD",
            "Gross Pay: USD 4250.50",
            "Gross Pay: £4250.50",
            "Gross Pay: 4250.50 GBP",
            "Gross Pay: GBP 4250.50",
            "Gross Pay: 4250.50 EURO",
            "Gross Pay: EURO 4250.50",
            "Gross Pay: 4250.50 EUR monthly",
            "Gross Pay: EUR 4250.50 monthly",
        )

        for (line in invalidGrossPayLines) {
            assertNull("Expected null for: $line", PayslipGrossPayParser.parse(line))
        }

        val invalidDeductionsLines = listOf(
            "Total Deductions: EUR850.25",
            "Total Deductions: eur850.25",
            "Total Deductions: 1,23.45 EUR",
            "Total Deductions: 850.2 EUR",
            "Total Deductions: 850 EUR",
            "Total Deductions: €850.25 EUR",
            "Total Deductions: EUR 850.25 €",
            "Total Deductions: EUR 850.25 EUR",
            "Total Deductions: 850.25 € €",
            "Total Deductions: 850.25 USD",
            "Total Deductions: GBP 850.25",
            "Total Deductions: £850.25",
            "Total Deductions: 850.25 EUR monthly",
        )

        for (line in invalidDeductionsLines) {
            assertNull("Expected null for: $line", PayslipGrossPayParser.parseTotalDeductions(line))
        }
    }
}
