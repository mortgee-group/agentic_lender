package com.mortgee.al_mobile.ui.valuation

import com.mortgee.al_mobile.data.network.PropertyValuationRequestDto
import com.mortgee.al_mobile.ui.loan.IrishCounties
import java.math.BigDecimal

enum class ValuationField {
    COUNTY,
    FLOOR_AREA,
    BEDROOMS,
    BATHROOMS,
    YEAR_BUILT,
    PROPERTY_TYPE,
    BER_RATING,
}

data class PropertyValuationForm(
    val county: String = "",
    val floorArea: String = "",
    val bedrooms: String = "",
    val bathrooms: String = "",
    val yearBuilt: String = "",
    val propertyType: String = "",
    val berRating: String = "",
)

object PropertyValuationOptions {
    private val NORTHERN_IRELAND_COUNTIES = setOf(
        "Antrim",
        "Armagh",
        "Derry",
        "Down",
        "Fermanagh",
        "Tyrone",
    )

    val COUNTIES: List<String> = IrishCounties.NAMES.filterNot { it in NORTHERN_IRELAND_COUNTIES }

    val PROPERTY_TYPES: List<String> = listOf(
        "APARTMENT",
        "DETACHED",
        "SEMI_DETACHED",
        "TERRACED",
        "END_OF_TERRACE",
        "BUNGALOW",
        "DUPLEX",
        "SITE",
        "TOWN_HOUSE",
        "HOUSE",
        "STUDIO",
    )

    val BER_RATINGS: List<String> = listOf(
        "A1", "A2", "A3",
        "B1", "B2", "B3",
        "C1", "C2", "C3",
        "D1", "D2",
        "E1", "E2",
        "F", "G",
    )
}

sealed interface PropertyValuationValidation {
    data class Valid(val request: PropertyValuationRequestDto) : PropertyValuationValidation
    data class Invalid(val errors: Map<ValuationField, String>) : PropertyValuationValidation
}

private const val MIN_YEAR_BUILT = 1800
private const val MAX_YEAR_BUILT = 2030

private val ASCII_DIGITS_REGEX = Regex("^[0-9]+$")
private val POSITIVE_DECIMAL_REGEX = Regex("^[0-9]+(\\.[0-9]+)?$")

private val VALID_COUNTIES = PropertyValuationOptions.COUNTIES.toSet()
private val VALID_PROPERTY_TYPES = PropertyValuationOptions.PROPERTY_TYPES.toSet()
private val VALID_BER_RATINGS = PropertyValuationOptions.BER_RATINGS.toSet()

fun validatePropertyValuation(form: PropertyValuationForm): PropertyValuationValidation {
    val errors = linkedMapOf<ValuationField, String>()

    val county = form.county.takeIf { it in VALID_COUNTIES } ?: run {
        errors[ValuationField.COUNTY] =
            if (form.county.isBlank()) "Select a county" else "Select a valid Republic of Ireland county"
        null
    }
    val floorArea = parsePositiveFloorArea(form.floorArea) ?: run {
        errors[ValuationField.FLOOR_AREA] =
            if (form.floorArea.isBlank()) "Enter floor area" else "Enter a valid positive floor area"
        null
    }
    val bedrooms = parseNonNegativeInt(form.bedrooms) ?: run {
        errors[ValuationField.BEDROOMS] =
            if (form.bedrooms.isBlank()) "Enter number of bedrooms" else "Enter a valid non-negative whole number"
        null
    }
    val bathrooms = parseNonNegativeInt(form.bathrooms) ?: run {
        errors[ValuationField.BATHROOMS] =
            if (form.bathrooms.isBlank()) "Enter number of bathrooms" else "Enter a valid non-negative whole number"
        null
    }
    val yearBuilt = parseNonNegativeInt(form.yearBuilt)?.takeIf { it in MIN_YEAR_BUILT..MAX_YEAR_BUILT } ?: run {
        errors[ValuationField.YEAR_BUILT] =
            if (form.yearBuilt.isBlank()) "Enter year built" else "Enter a year between $MIN_YEAR_BUILT and $MAX_YEAR_BUILT"
        null
    }
    val propertyType = form.propertyType.takeIf { it in VALID_PROPERTY_TYPES } ?: run {
        errors[ValuationField.PROPERTY_TYPE] =
            if (form.propertyType.isBlank()) "Select a property type" else "Select a valid property type"
        null
    }
    val berRating = form.berRating.takeIf { it in VALID_BER_RATINGS } ?: run {
        errors[ValuationField.BER_RATING] =
            if (form.berRating.isBlank()) "Select a BER rating" else "Select a valid BER rating"
        null
    }

    if (errors.isNotEmpty()) {
        return PropertyValuationValidation.Invalid(errors)
    }

    return PropertyValuationValidation.Valid(
        PropertyValuationRequestDto(
            county = county!!,
            floorArea = floorArea!!,
            bedrooms = bedrooms!!,
            bathrooms = bathrooms!!,
            yearBuilt = yearBuilt!!,
            propertyType = propertyType!!,
            berRating = berRating!!,
        ),
    )
}

private fun parsePositiveFloorArea(raw: String): Double? {
    val trimmed = raw.trim()
    if (!POSITIVE_DECIMAL_REGEX.matches(trimmed)) return null
    val original = trimmed.toBigDecimalOrNull() ?: return null
    if (original <= BigDecimal.ZERO) return null
    val parsed = trimmed.toDoubleOrNull() ?: return null
    if (!parsed.isFinite() || parsed <= 0.0) return null
    if (BigDecimal.valueOf(parsed).compareTo(original) != 0) return null
    return parsed
}

private fun parseNonNegativeInt(raw: String): Int? {
    val trimmed = raw.trim()
    if (!ASCII_DIGITS_REGEX.matches(trimmed)) return null
    return trimmed.toIntOrNull()?.takeIf { it >= 0 }
}
