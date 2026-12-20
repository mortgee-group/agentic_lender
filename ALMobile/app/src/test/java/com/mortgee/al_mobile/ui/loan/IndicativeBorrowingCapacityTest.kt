package com.mortgee.al_mobile.ui.loan

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IndicativeBorrowingCapacityTest {
    @Test
    fun projectMultiplierUsesOnlyAnnualGrossIncome() {
        assertAmount("210000", indicativeBorrowingCapacity("60000"))
        assertAmount("210000.35", indicativeBorrowingCapacity(" 60000.10 "))
    }

    @Test
    fun decimalCalculationPreservesExactFractionalCentUntilPresentation() {
        assertAmount("210000.035", indicativeBorrowingCapacity("60000.01"))
        assertAmount("0.035", indicativeBorrowingCapacity("0.01"))
    }

    @Test
    fun absentInvalidAndNonPositiveIncomeHaveNoEstimate() {
        for (raw in listOf(null, "", "  ", "0", "0.00", "-1", "+100", "1,000", "€1000",
            "1.001", ".50", "10.", "NaN", "Infinity", "1e3", "9007199254740993", "9".repeat(400))) {
            assertNull("Unexpected estimate for input $raw", indicativeBorrowingCapacity(raw))
        }
    }

    @Test
    fun finiteValidGrossWhoseMultipliedResultOverflowsIsUnavailable() {
        val raw = "1" + "0".repeat(308)
        assertTrue(requireNotNull(loanMoney(raw)).isFinite())
        assertNull(indicativeBorrowingCapacity(raw))
    }

    private fun assertAmount(expected: String, actual: BigDecimal?) {
        assertEquals(0, BigDecimal(expected).compareTo(requireNotNull(actual)))
    }
}
