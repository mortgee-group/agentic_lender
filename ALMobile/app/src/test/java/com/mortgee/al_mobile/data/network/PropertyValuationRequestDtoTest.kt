package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import com.squareup.moshi.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PropertyValuationRequestDtoTest {

    private val moshi = NetworkModule.provideMoshi()

    @Test
    fun serialize_producesExpectedSevenKeysAndTypedValues() {
        val request = PropertyValuationRequestDto(
            county = "Kilkenny",
            floorArea = 120.5,
            bedrooms = 3,
            bathrooms = 2,
            yearBuilt = 2005,
            propertyType = "SEMI_DETACHED",
            berRating = "B2",
        )

        val json = moshi.adapter(PropertyValuationRequestDto::class.java).toJson(request)
        assertNotNull(json)

        val mapType = Types.newParameterizedType(
            Map::class.java,
            String::class.java,
            Any::class.java,
        )
        val decoded = moshi.adapter<Map<String, Any?>>(mapType).fromJson(json)
        assertNotNull(decoded)
        val map = decoded!!

        assertEquals(
            setOf(
                "county",
                "floor_area",
                "bedrooms",
                "bathrooms",
                "year_built",
                "property_type",
                "ber_rating",
            ),
            map.keys,
        )
        assertEquals(7, map.size)

        assertEquals("Kilkenny", map["county"])
        assertEquals("SEMI_DETACHED", map["property_type"])
        assertEquals("B2", map["ber_rating"])

        assertTrue(map["floor_area"] is Number)
        assertFalse(map["floor_area"] is String)
        assertEquals(120.5, (map["floor_area"] as Number).toDouble(), 0.0)

        assertTrue(map["bedrooms"] is Number)
        assertFalse(map["bedrooms"] is String)
        assertEquals(3.0, (map["bedrooms"] as Number).toDouble(), 0.0)

        assertTrue(map["bathrooms"] is Number)
        assertFalse(map["bathrooms"] is String)
        assertEquals(2.0, (map["bathrooms"] as Number).toDouble(), 0.0)

        assertTrue(map["year_built"] is Number)
        assertFalse(map["year_built"] is String)
        assertEquals(2005.0, (map["year_built"] as Number).toDouble(), 0.0)

        assertFalse(json.contains("\"120.5\""))
        assertFalse(json.contains("\"3\""))
        assertFalse(json.contains("\"2\""))
        assertFalse(json.contains("\"2005\""))
    }
}
