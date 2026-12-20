package com.mortgee.al_mobile.ui.valuation

import com.mortgee.al_mobile.data.network.PropertyValuationRequestDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PropertyValuationFormTest {

    private val validForm = PropertyValuationForm(
        county = "Kilkenny",
        floorArea = "120.5",
        bedrooms = "3",
        bathrooms = "2",
        yearBuilt = "2005",
        propertyType = "DETACHED",
        berRating = "B2",
    )

    @Test
    fun validKilkennyFormProducesExactDto() {
        val result = validatePropertyValuation(validForm)
        assertEquals(
            PropertyValuationValidation.Valid(
                PropertyValuationRequestDto(
                    county = "Kilkenny",
                    floorArea = 120.5,
                    bedrooms = 3,
                    bathrooms = 2,
                    yearBuilt = 2005,
                    propertyType = "DETACHED",
                    berRating = "B2",
                ),
            ),
            result,
        )
    }

    @Test
    fun acceptsYearBoundsZeroRoomsAndNumericWhitespace() {
        val lower = validatePropertyValuation(
            validForm.copy(floorArea = " 85 ", bedrooms = " 0 ", bathrooms = "0", yearBuilt = "1800"),
        )
        assertEquals(
            PropertyValuationValidation.Valid(
                PropertyValuationRequestDto(
                    county = "Kilkenny",
                    floorArea = 85.0,
                    bedrooms = 0,
                    bathrooms = 0,
                    yearBuilt = 1800,
                    propertyType = "DETACHED",
                    berRating = "B2",
                ),
            ),
            lower,
        )

        val upper = validatePropertyValuation(validForm.copy(yearBuilt = " 2030 "))
        assertEquals(
            PropertyValuationValidation.Valid(
                PropertyValuationRequestDto(
                    county = "Kilkenny",
                    floorArea = 120.5,
                    bedrooms = 3,
                    bathrooms = 2,
                    yearBuilt = 2030,
                    propertyType = "DETACHED",
                    berRating = "B2",
                ),
            ),
            upper,
        )
    }

    @Test
    fun canonicalOptionSetsMatchExactListsAndAllChoicesAreAccepted() {
        val expectedCounties = listOf(
            "Carlow", "Cavan", "Clare", "Cork", "Donegal", "Dublin", "Galway", "Kerry",
            "Kildare", "Kilkenny", "Laois", "Leitrim", "Limerick", "Longford", "Louth", "Mayo",
            "Meath", "Monaghan", "Offaly", "Roscommon", "Sligo", "Tipperary", "Waterford",
            "Westmeath", "Wexford", "Wicklow",
        )
        val expectedPropertyTypes = listOf(
            "APARTMENT", "DETACHED", "SEMI_DETACHED", "TERRACED", "END_OF_TERRACE",
            "BUNGALOW", "DUPLEX", "SITE", "TOWN_HOUSE", "HOUSE", "STUDIO",
        )
        val expectedBerRatings = listOf(
            "A1", "A2", "A3", "B1", "B2", "B3", "C1", "C2", "C3", "D1", "D2", "E1", "E2", "F", "G",
        )

        assertEquals(expectedCounties, PropertyValuationOptions.COUNTIES)
        assertEquals(expectedPropertyTypes, PropertyValuationOptions.PROPERTY_TYPES)
        assertEquals(expectedBerRatings, PropertyValuationOptions.BER_RATINGS)

        for (county in expectedCounties) {
            val result = validatePropertyValuation(validForm.copy(county = county))
            assertTrue("Expected valid county $county", result is PropertyValuationValidation.Valid)
            assertEquals(county, (result as PropertyValuationValidation.Valid).request.county)
        }
        for (type in expectedPropertyTypes) {
            val result = validatePropertyValuation(validForm.copy(propertyType = type))
            assertTrue("Expected valid propertyType $type", result is PropertyValuationValidation.Valid)
            assertEquals(type, (result as PropertyValuationValidation.Valid).request.propertyType)
        }
        for (ber in expectedBerRatings) {
            val result = validatePropertyValuation(validForm.copy(berRating = ber))
            assertTrue("Expected valid berRating $ber", result is PropertyValuationValidation.Valid)
            assertEquals(ber, (result as PropertyValuationValidation.Valid).request.berRating)
        }
    }

    @Test
    fun rejectsNorthernIrelandCountiesCoPrefixAndDisallowedOptions() {
        val invalidCounties = listOf(
            "Antrim", "Armagh", "Derry", "Down", "Fermanagh", "Tyrone",
            "Co. Kilkenny", "Co. Dublin", "co. Cork", " Kilkenny ",
        )
        for (county in invalidCounties) {
            assertInvalidFields(validForm.copy(county = county), setOf(ValuationField.COUNTY))
        }
        for (type in listOf("COMMERCIAL", "OTHER", "detached", " DETACHED ")) {
            assertInvalidFields(validForm.copy(propertyType = type), setOf(ValuationField.PROPERTY_TYPE))
        }
        for (ber in listOf("EXEMPT", "b2", "A4", " B2 ")) {
            assertInvalidFields(validForm.copy(berRating = ber), setOf(ValuationField.BER_RATING))
        }
    }

    @Test
    fun rejectsInvalidFloorAreaValues() {
        val invalidFloors = listOf(
            "0", "0.0", "-1", "-120.5", "+120.5", "NaN", "Infinity", "-Infinity",
            "1" + "0".repeat(310), "1e2", "1.5E2", "100,5", "1,200", "abc", ".5", "5.",
            "100.1234567890123456789", "9007199254740993",
        )
        for (floor in invalidFloors) {
            assertInvalidFields(validForm.copy(floorArea = floor), setOf(ValuationField.FLOOR_AREA))
        }
    }

    @Test
    fun rejectsInvalidRoomCountsAndYearBounds() {
        val invalidRooms = listOf("-1", "+2", "1.5", "2.0", "2147483648", "three")
        for (rooms in invalidRooms) {
            assertInvalidFields(validForm.copy(bedrooms = rooms), setOf(ValuationField.BEDROOMS))
            assertInvalidFields(validForm.copy(bathrooms = rooms), setOf(ValuationField.BATHROOMS))
        }

        val invalidYears = listOf("1799", "2031", "0", "-2000", "+2000", "2000.5", "2147483648", "abcd")
        for (year in invalidYears) {
            assertInvalidFields(validForm.copy(yearBuilt = year), setOf(ValuationField.YEAR_BUILT))
        }
    }

    @Test
    fun blankFormReportsAllSevenFieldsAndNeverReturnsRequest() {
        assertInvalidFields(
            PropertyValuationForm(),
            setOf(
                ValuationField.COUNTY,
                ValuationField.FLOOR_AREA,
                ValuationField.BEDROOMS,
                ValuationField.BATHROOMS,
                ValuationField.YEAR_BUILT,
                ValuationField.PROPERTY_TYPE,
                ValuationField.BER_RATING,
            ),
        )
    }

    private fun assertInvalidFields(form: PropertyValuationForm, expectedFields: Set<ValuationField>) {
        val result = validatePropertyValuation(form)
        assertTrue("Expected Invalid for $form, got $result", result is PropertyValuationValidation.Invalid)
        val errors = (result as PropertyValuationValidation.Invalid).errors
        assertEquals(expectedFields, errors.keys)
        assertTrue(errors.values.all { it.isNotBlank() })
    }
}
