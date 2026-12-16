package com.mortgee.al_mobile.ui.loan

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.ocr.PayslipPayFrequency
import com.mortgee.al_mobile.data.ocr.PayslipPhotoAnalysisResult
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

internal object PayslipReviewDialogTags {
    const val GROSS_PAY_VALUE = "payslip_review_gross_pay_value"
    const val TOTAL_DEDUCTIONS_VALUE = "payslip_review_total_deductions_value"
    const val PAY_FREQUENCY_VALUE = "payslip_review_pay_frequency_value"
    const val ESTIMATED_ANNUAL_GROSS_VALUE = "payslip_review_estimated_annual_gross_value"
}

@Composable
internal fun PayslipReviewDialog(
    result: PayslipPhotoAnalysisResult,
    onApplyEstimate: (BigDecimal) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val configuration = LocalConfiguration.current
    val appLocale = ConfigurationCompat.getLocales(configuration).get(0) ?: Locale.getDefault()
    val notFoundText = stringResource(R.string.payslip_review_not_found)

    val grossPayDisplay = result.grossPay?.let { formatEurAmount(it, appLocale) } ?: notFoundText
    val totalDeductionsDisplay = result.totalDeductions?.let { formatEurAmount(it, appLocale) } ?: notFoundText
    val payFrequencyDisplay = result.payFrequency?.let { stringResource(it.labelRes()) } ?: notFoundText
    val validAnnualEstimate = result.annualGrossEstimate?.takeIf { it.signum() > 0 }

    AlertDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(R.string.payslip_review_title))
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PayslipReviewField(
                    label = stringResource(R.string.payslip_review_gross_pay_label),
                    value = grossPayDisplay,
                    valueTestTag = PayslipReviewDialogTags.GROSS_PAY_VALUE,
                )

                PayslipReviewField(
                    label = stringResource(R.string.payslip_review_total_deductions_label),
                    value = totalDeductionsDisplay,
                    valueTestTag = PayslipReviewDialogTags.TOTAL_DEDUCTIONS_VALUE,
                    supportingText = stringResource(R.string.payslip_review_deductions_not_debt),
                )

                PayslipReviewField(
                    label = stringResource(R.string.payslip_review_pay_frequency_label),
                    value = payFrequencyDisplay,
                    valueTestTag = PayslipReviewDialogTags.PAY_FREQUENCY_VALUE,
                )

                if (validAnnualEstimate != null) {
                    HorizontalDivider()
                    PayslipReviewField(
                        label = stringResource(R.string.payslip_review_estimated_annual_gross_label),
                        value = formatEurAmount(validAnnualEstimate, appLocale),
                        valueTestTag = PayslipReviewDialogTags.ESTIMATED_ANNUAL_GROSS_VALUE,
                    )
                }

                Text(
                    text = stringResource(R.string.payslip_review_estimate_disclaimer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            if (validAnnualEstimate != null) {
                TextButton(onClick = { onApplyEstimate(validAnnualEstimate) }) {
                    Text(text = stringResource(R.string.payslip_review_use_estimate))
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(R.string.payslip_review_keep_manual_entry))
                }
            }
        },
        dismissButton = if (validAnnualEstimate != null) {
            {
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(R.string.payslip_review_keep_manual_entry))
                }
            }
        } else {
            null
        },
    )
}

@Composable
private fun PayslipReviewField(
    label: String,
    value: String,
    valueTestTag: String,
    supportingText: String? = null,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag(valueTestTag),
        )
        if (supportingText != null) {
            Text(
                text = supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@StringRes
private fun PayslipPayFrequency.labelRes(): Int = when (this) {
    PayslipPayFrequency.WEEKLY -> R.string.payslip_review_frequency_weekly
    PayslipPayFrequency.FORTNIGHTLY -> R.string.payslip_review_frequency_fortnightly
    PayslipPayFrequency.FOUR_WEEKLY -> R.string.payslip_review_frequency_four_weekly
    PayslipPayFrequency.MONTHLY -> R.string.payslip_review_frequency_monthly
}

internal fun formatEurAmount(amount: BigDecimal, locale: Locale): String {
    val formatter = NumberFormat.getCurrencyInstance(locale).apply {
        currency = Currency.getInstance("EUR")
    }
    return formatter.format(amount)
}

@Preview(showBackground = true)
@Composable
private fun PayslipReviewDialogCompletePreview() {
    ALMobileTheme {
        PayslipReviewDialog(
            result = PayslipPhotoAnalysisResult(
                grossPay = BigDecimal("2500.00"),
                totalDeductions = BigDecimal("500.00"),
                payFrequency = PayslipPayFrequency.MONTHLY,
            ),
            onApplyEstimate = {},
            onDismiss = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun PayslipReviewDialogMissingFrequencyPreview() {
    ALMobileTheme {
        PayslipReviewDialog(
            result = PayslipPhotoAnalysisResult(
                grossPay = BigDecimal("2500.00"),
                totalDeductions = null,
                payFrequency = null,
            ),
            onApplyEstimate = {},
            onDismiss = {},
        )
    }
}
