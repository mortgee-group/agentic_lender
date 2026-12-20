package com.mortgee.al_mobile.ui.valuation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.session.SessionKey
import java.text.NumberFormat
import java.util.Locale

object PropertyValuationTags {
    const val BACK = "valuation_back"
    const val SIGN_IN_MESSAGE = "valuation_sign_in_message"
    const val COUNTY = "valuation_county"
    const val FLOOR_AREA = "valuation_floor_area"
    const val BEDROOMS = "valuation_bedrooms"
    const val BATHROOMS = "valuation_bathrooms"
    const val YEAR_BUILT = "valuation_year_built"
    const val PROPERTY_TYPE = "valuation_property_type"
    const val BER_RATING = "valuation_ber_rating"
    const val SEARCH = "valuation_search"
    const val OPTION_PREFIX = "valuation_option_"
    const val NO_MATCHES = "valuation_no_matches"
    const val PICKER_CANCEL = "valuation_picker_cancel"
    const val FORM_GUIDANCE = "valuation_form_guidance"
    const val ESTIMATE = "valuation_estimate"
    const val RETRY = "valuation_retry"
    const val LOADING = "valuation_loading"
    const val STATUS = "valuation_status"
    const val RESULT = "valuation_result"

    fun option(canonicalValue: String): String = "$OPTION_PREFIX$canonicalValue"
}

private enum class ValuationPicker {
    COUNTY,
    PROPERTY_TYPE,
    BER_RATING,
}

/**
 * Pure controlled property valuation screen.
 *
 * Host contract: the caller MUST supply session-sanitized `controller.visibleState()`
 * and owner-captured callbacks. When `state.owner` is null, the form and estimate
 * controls are hidden and only the back action and sign-in message are shown.
 */
@Composable
fun PropertyValuationScreen(
    state: PropertyValuationUiState,
    onEdit: (SessionKey, ValuationField, String) -> Unit,
    onEstimate: (SessionKey) -> Unit,
    onRetry: (SessionKey) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        val owner = state.owner
        if (owner == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                BackHeader(onBack = onBack)
                Text(
                    text = stringResource(R.string.property_valuation_sign_in_required),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .testTag(PropertyValuationTags.SIGN_IN_MESSAGE)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            return@Surface
        }

        key(owner) {
            val scrollState = rememberScrollState()
            var activePicker by remember { mutableStateOf<ValuationPicker?>(null) }
            var countySearchQuery by remember { mutableStateOf("") }

            val isLoading = state.status is PropertyValuationStatus.Loading
            val isRetryable = state.status is PropertyValuationStatus.Retryable
            val localValidation = validatePropertyValuation(state.form)
            val isLocalValid = localValidation is PropertyValuationValidation.Valid
            val localErrors = when (localValidation) {
                is PropertyValuationValidation.Valid -> emptyMap()
                is PropertyValuationValidation.Invalid -> localValidation.errors
            }
            val canSubmit = !isLoading && isLocalValid

            val countyError = displayedFieldError(
                field = ValuationField.COUNTY,
                rawValue = state.form.county,
                controllerErrors = state.fieldErrors,
                localErrors = localErrors,
            )
            val floorAreaError = displayedFieldError(
                field = ValuationField.FLOOR_AREA,
                rawValue = state.form.floorArea,
                controllerErrors = state.fieldErrors,
                localErrors = localErrors,
            )
            val bedroomsError = displayedFieldError(
                field = ValuationField.BEDROOMS,
                rawValue = state.form.bedrooms,
                controllerErrors = state.fieldErrors,
                localErrors = localErrors,
            )
            val bathroomsError = displayedFieldError(
                field = ValuationField.BATHROOMS,
                rawValue = state.form.bathrooms,
                controllerErrors = state.fieldErrors,
                localErrors = localErrors,
            )
            val yearBuiltError = displayedFieldError(
                field = ValuationField.YEAR_BUILT,
                rawValue = state.form.yearBuilt,
                controllerErrors = state.fieldErrors,
                localErrors = localErrors,
            )
            val propertyTypeError = displayedFieldError(
                field = ValuationField.PROPERTY_TYPE,
                rawValue = state.form.propertyType,
                controllerErrors = state.fieldErrors,
                localErrors = localErrors,
            )
            val berError = displayedFieldError(
                field = ValuationField.BER_RATING,
                rawValue = state.form.berRating,
                controllerErrors = state.fieldErrors,
                localErrors = localErrors,
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .imePadding()
                    .verticalScroll(scrollState)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BackHeader(onBack = onBack)

                ValuationPickerField(
                    label = stringResource(R.string.property_valuation_county_label),
                    displayValue = state.form.county.ifBlank {
                        stringResource(R.string.property_valuation_select_county)
                    },
                    hasSelection = state.form.county.isNotBlank(),
                    errorText = countyError,
                    enabled = !isLoading,
                    tag = PropertyValuationTags.COUNTY,
                    onClick = {
                        countySearchQuery = ""
                        activePicker = ValuationPicker.COUNTY
                    },
                )

                OutlinedTextField(
                    value = state.form.floorArea,
                    onValueChange = { onEdit(owner, ValuationField.FLOOR_AREA, it) },
                    label = { Text(stringResource(R.string.property_valuation_floor_area_label)) },
                    supportingText = {
                        Text(floorAreaError ?: stringResource(R.string.property_valuation_floor_area_hint))
                    },
                    isError = floorAreaError != null,
                    enabled = !isLoading,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(PropertyValuationTags.FLOOR_AREA),
                )

                OutlinedTextField(
                    value = state.form.bedrooms,
                    onValueChange = { onEdit(owner, ValuationField.BEDROOMS, it) },
                    label = { Text(stringResource(R.string.property_valuation_bedrooms_label)) },
                    supportingText = {
                        Text(bedroomsError ?: stringResource(R.string.property_valuation_bedrooms_hint))
                    },
                    isError = bedroomsError != null,
                    enabled = !isLoading,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(PropertyValuationTags.BEDROOMS),
                )

                OutlinedTextField(
                    value = state.form.bathrooms,
                    onValueChange = { onEdit(owner, ValuationField.BATHROOMS, it) },
                    label = { Text(stringResource(R.string.property_valuation_bathrooms_label)) },
                    supportingText = {
                        Text(bathroomsError ?: stringResource(R.string.property_valuation_bathrooms_hint))
                    },
                    isError = bathroomsError != null,
                    enabled = !isLoading,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(PropertyValuationTags.BATHROOMS),
                )

                OutlinedTextField(
                    value = state.form.yearBuilt,
                    onValueChange = { onEdit(owner, ValuationField.YEAR_BUILT, it) },
                    label = { Text(stringResource(R.string.property_valuation_year_built_label)) },
                    supportingText = {
                        Text(yearBuiltError ?: stringResource(R.string.property_valuation_year_built_hint))
                    },
                    isError = yearBuiltError != null,
                    enabled = !isLoading,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(PropertyValuationTags.YEAR_BUILT),
                )

                ValuationPickerField(
                    label = stringResource(R.string.property_valuation_property_type_label),
                    displayValue = if (state.form.propertyType.isNotBlank()) {
                        formatPropertyTypeLabel(state.form.propertyType)
                    } else {
                        stringResource(R.string.property_valuation_select_property_type)
                    },
                    hasSelection = state.form.propertyType.isNotBlank(),
                    errorText = propertyTypeError,
                    enabled = !isLoading,
                    tag = PropertyValuationTags.PROPERTY_TYPE,
                    onClick = { activePicker = ValuationPicker.PROPERTY_TYPE },
                )

                ValuationPickerField(
                    label = stringResource(R.string.property_valuation_ber_label),
                    displayValue = state.form.berRating.ifBlank {
                        stringResource(R.string.property_valuation_select_ber)
                    },
                    hasSelection = state.form.berRating.isNotBlank(),
                    errorText = berError,
                    enabled = !isLoading,
                    tag = PropertyValuationTags.BER_RATING,
                    onClick = { activePicker = ValuationPicker.BER_RATING },
                )

                if (!isLocalValid && !isLoading) {
                    Text(
                        text = stringResource(R.string.property_valuation_form_guidance),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(PropertyValuationTags.FORM_GUIDANCE),
                    )
                }

                if (isRetryable) {
                    Button(
                        onClick = { onRetry(owner) },
                        enabled = canSubmit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PropertyValuationTags.RETRY),
                    ) {
                        Text(stringResource(R.string.property_valuation_retry))
                    }
                } else {
                    Button(
                        onClick = { onEstimate(owner) },
                        enabled = canSubmit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PropertyValuationTags.ESTIMATE),
                    ) {
                        Text(stringResource(R.string.property_valuation_estimate))
                    }
                }

                ValuationStatusSection(status = state.status)
            }

            if (!isLoading) {
                when (activePicker) {
                    ValuationPicker.COUNTY -> CountyPickerDialog(
                        searchQuery = countySearchQuery,
                        onSearchQueryChange = { countySearchQuery = it },
                        onSelect = { canonicalCounty ->
                            onEdit(owner, ValuationField.COUNTY, canonicalCounty)
                            countySearchQuery = ""
                            activePicker = null
                        },
                        onDismiss = {
                            countySearchQuery = ""
                            activePicker = null
                        },
                    )

                    ValuationPicker.PROPERTY_TYPE -> OptionPickerDialog(
                        title = stringResource(R.string.property_valuation_property_type_label),
                        options = PropertyValuationOptions.PROPERTY_TYPES,
                        optionLabel = ::formatPropertyTypeLabel,
                        onSelect = { canonicalType ->
                            onEdit(owner, ValuationField.PROPERTY_TYPE, canonicalType)
                            activePicker = null
                        },
                        onDismiss = { activePicker = null },
                    )

                    ValuationPicker.BER_RATING -> OptionPickerDialog(
                        title = stringResource(R.string.property_valuation_ber_label),
                        options = PropertyValuationOptions.BER_RATINGS,
                        optionLabel = { it },
                        onSelect = { canonicalBer ->
                            onEdit(owner, ValuationField.BER_RATING, canonicalBer)
                            activePicker = null
                        },
                        onDismiss = { activePicker = null },
                    )

                    null -> Unit
                }
            }
        }
    }
}

@Composable
private fun BackHeader(onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = onBack,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(PropertyValuationTags.BACK),
        ) {
            Text(stringResource(R.string.property_valuation_back))
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.property_valuation_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun ValuationPickerField(
    label: String,
    displayValue: String,
    hasSelection: Boolean,
    errorText: String?,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val isError = errorText != null
    val borderColor = when {
        isError -> MaterialTheme.colorScheme.error
        !enabled -> MaterialTheme.colorScheme.outline.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.outline
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(4.dp))
        TextButton(
            onClick = onClick,
            enabled = enabled,
            border = BorderStroke(1.dp, borderColor),
            shape = MaterialTheme.shapes.small,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(tag)
                .semantics { contentDescription = "$label, $displayValue" },
        ) {
            Text(
                text = displayValue,
                style = MaterialTheme.typography.bodyLarge,
                color = when {
                    !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    hasSelection -> MaterialTheme.colorScheme.onSurface
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (errorText != null) {
            Text(
                text = errorText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 16.dp, top = 4.dp),
            )
        }
    }
}

@Composable
private fun CountyPickerDialog(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val trimmed = searchQuery.trim()
    val matches = if (trimmed.isEmpty()) {
        PropertyValuationOptions.COUNTIES
    } else {
        PropertyValuationOptions.COUNTIES.filter { it.contains(trimmed, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.property_valuation_county_label)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = { Text(stringResource(R.string.property_valuation_county_search_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(PropertyValuationTags.SEARCH),
                )
                if (matches.isEmpty()) {
                    Text(
                        text = stringResource(R.string.property_valuation_no_matches),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(vertical = 8.dp)
                            .testTag(PropertyValuationTags.NO_MATCHES),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                    ) {
                        items(items = matches, key = { it }) { county ->
                            TextButton(
                                onClick = { onSelect(county) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag(PropertyValuationTags.option(county)),
                            ) {
                                Text(
                                    text = county,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(PropertyValuationTags.PICKER_CANCEL),
            ) {
                Text(stringResource(R.string.property_valuation_cancel))
            }
        },
    )
}

@Composable
private fun OptionPickerDialog(
    title: String,
    options: List<String>,
    optionLabel: (String) -> String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
            ) {
                items(items = options, key = { it }) { option ->
                    TextButton(
                        onClick = { onSelect(option) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PropertyValuationTags.option(option)),
                    ) {
                        Text(
                            text = optionLabel(option),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(PropertyValuationTags.PICKER_CANCEL),
            ) {
                Text(stringResource(R.string.property_valuation_cancel))
            }
        },
    )
}

@Composable
private fun ValuationStatusSection(status: PropertyValuationStatus) {
    when (status) {
        is PropertyValuationStatus.Idle -> Unit

        is PropertyValuationStatus.Loading -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .testTag(PropertyValuationTags.LOADING)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(
                    text = stringResource(R.string.property_valuation_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        is PropertyValuationStatus.IndicativeEstimate -> {
            val formatted = formatIndicativeEur(status.eur)
            if (formatted != null) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(PropertyValuationTags.RESULT)
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.property_valuation_result_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = formatted,
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = stringResource(R.string.property_valuation_result_disclaimer),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            } else {
                StatusMessageBanner(
                    message = stringResource(R.string.property_valuation_status_unavailable),
                )
            }
        }

        is PropertyValuationStatus.Invalid -> StatusMessageBanner(
            message = stringResource(R.string.property_valuation_status_invalid),
        )

        is PropertyValuationStatus.Unauthenticated -> StatusMessageBanner(
            message = stringResource(R.string.property_valuation_status_unauthenticated),
        )

        is PropertyValuationStatus.Denied -> StatusMessageBanner(
            message = stringResource(R.string.property_valuation_status_denied),
        )

        is PropertyValuationStatus.Retryable -> StatusMessageBanner(
            message = stringResource(R.string.property_valuation_status_retryable),
        )

        is PropertyValuationStatus.Unavailable -> StatusMessageBanner(
            message = stringResource(R.string.property_valuation_status_unavailable),
        )
    }
}

@Composable
private fun StatusMessageBanner(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(PropertyValuationTags.STATUS)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(16.dp),
        )
    }
}

private fun displayedFieldError(
    field: ValuationField,
    rawValue: String,
    controllerErrors: Map<ValuationField, String>,
    localErrors: Map<ValuationField, String>,
): String? {
    controllerErrors[field]?.takeIf { it.isNotBlank() }?.let { return it }
    if (rawValue.isNotBlank()) {
        localErrors[field]?.takeIf { it.isNotBlank() }?.let { return it }
    }
    return null
}

private fun formatPropertyTypeLabel(code: String): String =
    code.lowercase(Locale.ROOT)
        .split('_')
        .filter { it.isNotEmpty() }
        .joinToString(" ") { part ->
            part.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) }
        }

private fun formatIndicativeEur(amount: Double): String? {
    if (!amount.isFinite() || amount <= 0.0) return null
    return NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IE")).format(amount)
}
