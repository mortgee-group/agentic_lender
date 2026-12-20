package com.mortgee.al_mobile.ui.loan

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.os.ConfigurationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mortgee.al_mobile.data.model.LoanField
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IndicativeBorrowingCapacityPanelTest {
    @get:Rule val composeRule = createComposeRule()
    private var draft by mutableStateOf(LoanDraft())

    private fun show() {
        composeRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LoanFinanceFields(
                    draft = draft, errors = emptyMap(), enabled = true,
                    onEdit = { field, text -> draft = draft.edit(field, text) },
                    onDebt = { hasDebt -> draft = draft.chooseDebt(hasDebt) },
                )
            }
        }
    }

    private fun expectedEur(amount: String): String {
        val config = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration
        val locale = ConfigurationCompat.getLocales(config).get(0) ?: Locale.ROOT
        return NumberFormat.getCurrencyInstance(locale).apply {
            currency = Currency.getInstance("EUR")
            minimumFractionDigits = 2
            maximumFractionDigits = 2
        }.format(BigDecimal(amount))
    }

    private fun capacity() = composeRule.onNodeWithTag(INDICATIVE_BORROWING_CAPACITY_TAG)
    private fun edit(field: LoanField, raw: String) = composeRule.onNodeWithTag(field.path)
        .performScrollTo().performTextReplacement(raw)

    @Test fun positiveIncomeShowsLocalizedEstimateAndNonBindingExplanation() {
        show()
        capacity().assertDoesNotExist()
        edit(LoanField.INCOME, "60000")
        capacity().assertIsDisplayed()
            .assertTextContains("Indicative borrowing capacity")
            .assertTextContains(expectedEur("210000.00"))
            .assertTextContains("Project estimate: 3.5 × annual gross income only. Debt, deposit and mortgage term are not considered. This is not lender approval or a guarantee; the final lender decision may differ.")
        edit(LoanField.INCOME, "60000.01")
        capacity().assertTextContains(expectedEur("210000.04"))
        composeRule.runOnIdle { assertEquals("60000.01", draft[LoanField.INCOME]) }
        for (invalid in listOf("0", "-1", "60000.001", "")) {
            edit(LoanField.INCOME, invalid)
            capacity().assertDoesNotExist()
        }
    }

    @Test fun otherFinancialEditsDoNotChangeEstimateAndDraftIncomeRefreshesIt() {
        draft = draft.edit(LoanField.INCOME, "60000")
        show()
        composeRule.onNodeWithText("Yes").performScrollTo().performClick()
        edit(LoanField.DEBT, "12000")
        edit(LoanField.DEPOSIT, "50000")
        edit(LoanField.TERM, "25")
        edit(LoanField.PRICE, "300000")
        capacity().performScrollTo().assertIsDisplayed().assertTextContains(expectedEur("210000.00"))
        composeRule.onNodeWithText("No").performScrollTo().performClick()
        capacity().performScrollTo().assertTextContains(expectedEur("210000.00"))
        // Same immutable draft edit used when an accepted OCR estimate is applied to gross income.
        composeRule.runOnIdle { draft = draft.edit(LoanField.INCOME, "70000") }
        capacity().performScrollTo().assertTextContains(expectedEur("245000.00"))
    }
}
