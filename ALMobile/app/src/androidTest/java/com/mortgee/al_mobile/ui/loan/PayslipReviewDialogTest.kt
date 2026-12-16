package com.mortgee.al_mobile.ui.loan

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.os.ConfigurationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mortgee.al_mobile.data.ocr.PayslipPayFrequency
import com.mortgee.al_mobile.data.ocr.PayslipPhotoAnalysisResult
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import java.math.BigDecimal
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PayslipReviewDialogTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun appLocale(): Locale {
        val configuration = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .resources
            .configuration
        return ConfigurationCompat.getLocales(configuration).get(0) ?: Locale.getDefault()
    }

    @Test
    fun displaysRecognizedFieldsAndAppliesExactEstimateOnceOnExplicitClick() {
        val syntheticGross = BigDecimal("1234.567")
        val syntheticDeductions = BigDecimal("321.45")
        val result = PayslipPhotoAnalysisResult(
            grossPay = syntheticGross,
            totalDeductions = syntheticDeductions,
            payFrequency = PayslipPayFrequency.MONTHLY,
        )
        val expectedExactAnnual = BigDecimal("14814.804")
        assertEquals(expectedExactAnnual, result.annualGrossEstimate)

        val locale = appLocale()
        val appliedEstimates = mutableListOf<BigDecimal>()
        var dismissCount = 0

        composeRule.setContent {
            ALMobileTheme {
                PayslipReviewDialog(
                    result = result,
                    onApplyEstimate = { appliedEstimates.add(it) },
                    onDismiss = { dismissCount++ },
                )
            }
        }

        composeRule.onNodeWithText("Review payslip").assertIsDisplayed()
        composeRule.onNodeWithText("Gross pay (period)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PayslipReviewDialogTags.GROSS_PAY_VALUE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(formatEurAmount(syntheticGross, locale))

        composeRule.onNodeWithText("Total deductions (period)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PayslipReviewDialogTags.TOTAL_DEDUCTIONS_VALUE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(formatEurAmount(syntheticDeductions, locale))
        composeRule.onNodeWithText("Payslip deductions are not existing household debt.")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithText("Pay frequency").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PayslipReviewDialogTags.PAY_FREQUENCY_VALUE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Monthly")

        composeRule.onNodeWithText("Estimated annual gross pay").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PayslipReviewDialogTags.ESTIMATED_ANNUAL_GROSS_VALUE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(formatEurAmount(expectedExactAnnual, locale))

        composeRule.onNodeWithText(
            "Only use this estimate if it represents your household’s annual gross income. You can edit it in the form.",
        ).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Keep manual entry").assertIsDisplayed()
        composeRule.onNodeWithText("Use estimate").assertIsDisplayed()

        assertEquals(0, appliedEstimates.size)
        assertEquals(0, dismissCount)

        composeRule.onNodeWithText("Use estimate").performClick()

        assertEquals(1, appliedEstimates.size)
        assertEquals(expectedExactAnnual, appliedEstimates.single())
        assertEquals(0, expectedExactAnnual.compareTo(appliedEstimates.single()))
        assertEquals(0, dismissCount)
    }

    @Test
    fun missingFrequencyShowsNotFoundAndPreventsApply() {
        val syntheticGross = BigDecimal("2500.00")
        val result = PayslipPhotoAnalysisResult(
            grossPay = syntheticGross,
            totalDeductions = null,
            payFrequency = null,
        )
        val locale = appLocale()
        val appliedEstimates = mutableListOf<BigDecimal>()
        var dismissCount = 0

        composeRule.setContent {
            ALMobileTheme {
                PayslipReviewDialog(
                    result = result,
                    onApplyEstimate = { appliedEstimates.add(it) },
                    onDismiss = { dismissCount++ },
                )
            }
        }

        composeRule.onNodeWithText("Review payslip").assertIsDisplayed()
        composeRule.onNodeWithTag(PayslipReviewDialogTags.GROSS_PAY_VALUE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(formatEurAmount(syntheticGross, locale))
        composeRule.onNodeWithTag(PayslipReviewDialogTags.TOTAL_DEDUCTIONS_VALUE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Not found")
        composeRule.onNodeWithTag(PayslipReviewDialogTags.PAY_FREQUENCY_VALUE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Not found")

        composeRule.onNodeWithText("Estimated annual gross pay").assertDoesNotExist()
        composeRule.onNodeWithTag(PayslipReviewDialogTags.ESTIMATED_ANNUAL_GROSS_VALUE).assertDoesNotExist()
        composeRule.onNodeWithText("Use estimate").assertDoesNotExist()

        composeRule.onNodeWithText("Keep manual entry").assertIsDisplayed().performClick()

        assertEquals(0, appliedEstimates.size)
        assertEquals(1, dismissCount)
    }

    @Test
    fun nonPositiveEstimateHidesEstimateAndPreventsApply() {
        val result = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("0.00"),
            totalDeductions = BigDecimal("0.00"),
            payFrequency = PayslipPayFrequency.WEEKLY,
        )
        val appliedEstimates = mutableListOf<BigDecimal>()
        var dismissCount = 0

        composeRule.setContent {
            ALMobileTheme {
                PayslipReviewDialog(
                    result = result,
                    onApplyEstimate = { appliedEstimates.add(it) },
                    onDismiss = { dismissCount++ },
                )
            }
        }

        composeRule.onNodeWithTag(PayslipReviewDialogTags.PAY_FREQUENCY_VALUE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Weekly")
        composeRule.onNodeWithText("Estimated annual gross pay").assertDoesNotExist()
        composeRule.onNodeWithText("Use estimate").assertDoesNotExist()
        composeRule.onNodeWithText("Keep manual entry").assertIsDisplayed()
        assertEquals(0, appliedEstimates.size)
        assertEquals(0, dismissCount)
    }

    @Test
    fun keepManualEntryDismissesWithoutApplying() {
        val result = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("2000.00"),
            totalDeductions = BigDecimal("400.00"),
            payFrequency = PayslipPayFrequency.FORTNIGHTLY,
        )
        val appliedEstimates = mutableListOf<BigDecimal>()
        var dismissCount = 0
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            ALMobileTheme {
                if (showDialog) {
                    PayslipReviewDialog(
                        result = result,
                        onApplyEstimate = { appliedEstimates.add(it) },
                        onDismiss = {
                            dismissCount++
                            showDialog = false
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Review payslip").assertIsDisplayed()
        composeRule.onNodeWithText("Use estimate").assertIsDisplayed()
        composeRule.onNodeWithText("Keep manual entry").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        assertEquals(0, appliedEstimates.size)
        composeRule.onNodeWithText("Review payslip").assertDoesNotExist()
    }

    @Test
    fun backPressDismissesWithoutApplying() {
        val result = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("2000.00"),
            totalDeductions = BigDecimal("400.00"),
            payFrequency = PayslipPayFrequency.FORTNIGHTLY,
        )
        val appliedEstimates = mutableListOf<BigDecimal>()
        var dismissCount = 0
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            ALMobileTheme {
                if (showDialog) {
                    PayslipReviewDialog(
                        result = result,
                        onApplyEstimate = { appliedEstimates.add(it) },
                        onDismiss = {
                            dismissCount++
                            showDialog = false
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Review payslip").assertIsDisplayed()
        composeRule.onNodeWithText("Use estimate").assertIsDisplayed()
        composeRule.onNodeWithText("Keep manual entry").assertIsDisplayed()
        composeRule.waitForIdle()

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        instrumentation.waitForIdleSync()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        assertEquals(0, appliedEstimates.size)
        composeRule.onNodeWithText("Review payslip").assertDoesNotExist()
    }
}
