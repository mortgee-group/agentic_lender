package com.mortgee.al_mobile.ui.loan

import java.math.BigDecimal

private val PROJECT_INCOME_MULTIPLIER = BigDecimal("3.5")

/**
 * Project-only indicative estimate, following AL-AI /api/v1/ai/assess's 3.5× annual gross income.
 * This is not a lending decision or regulatory limit. No other loan inputs participate.
 * Keep the exact decimal result; presentation formatting belongs to the caller.
 */
internal fun indicativeBorrowingCapacity(annualGrossIncome: String?): BigDecimal? {
    val raw = annualGrossIncome ?: return null
    // Accept only amounts in the existing loan form's EUR input domain; zero has no estimate.
    val validIncome = loanMoney(raw) ?: return null
    if (validIncome <= 0.0) return null
    val gross = raw.trim().toBigDecimalOrNull() ?: return null
    val estimate = gross.multiply(PROJECT_INCOME_MULTIPLIER)
    // An estimate outside the application's finite numeric domain is unavailable, not infinity.
    return estimate.takeIf { it.toDouble().isFinite() }
}
