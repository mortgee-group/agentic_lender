package com.mortgee.al_mobile.ui.loan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import com.mortgee.al_mobile.R
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

internal const val INDICATIVE_BORROWING_CAPACITY_TAG = "indicative_borrowing_capacity"

@Composable
internal fun IndicativeBorrowingCapacityPanel(annualGrossIncome: String) {
    // Derive only from the current income field; invalid or absent input shows no estimate.
    val estimate = indicativeBorrowingCapacity(annualGrossIncome) ?: return
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current).get(0) ?: Locale.ROOT
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(INDICATIVE_BORROWING_CAPACITY_TAG)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(text = stringResource(R.string.borrowing_capacity_indicative_label),
            style = MaterialTheme.typography.labelMedium)
        Text(text = formatIndicativeCapacity(estimate, locale),
            style = MaterialTheme.typography.bodyLarge)
        Text(text = stringResource(R.string.borrowing_capacity_indicative_disclaimer),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun formatIndicativeCapacity(amount: BigDecimal, locale: Locale): String {
    val formatter = NumberFormat.getCurrencyInstance(locale).apply {
        currency = Currency.getInstance("EUR")
        minimumFractionDigits = 2
        maximumFractionDigits = 2
        roundingMode = RoundingMode.HALF_EVEN
    }
    return formatter.format(amount.setScale(2, RoundingMode.HALF_EVEN))
}
