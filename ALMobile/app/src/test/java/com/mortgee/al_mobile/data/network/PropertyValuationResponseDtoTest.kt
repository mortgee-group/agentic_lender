package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PropertyValuationResponseDtoTest {

    private val moshi = NetworkModule.provideMoshi()

    @Test
    fun parse_validContractResponse_returnsDto() {
        val rawJson = """{"model":"rf","prediction":509479.25}"""

        val result = PropertyValuationResponseParser.parse(rawJson, moshi)

        assertNotNull(result)
        assertEquals("rf", result!!.model)
        assertEquals(509479.25, result.prediction, 0.0)
    }

    @Test
    fun parse_zeroOrNegativePrediction_failsClosed() {
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":0}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":0.0}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":-0.0}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":-509479.25}""", moshi))
    }

    @Test
    fun parse_nanOrInfinityOrOverflow_failsClosed() {
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":NaN}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":Infinity}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":-Infinity}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":1e309}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":-1e309}""", moshi))
    }

    @Test
    fun parse_malformedOrNullOrNonObject_failsClosed() {
        assertNull(PropertyValuationResponseParser.parse(null, moshi))
        assertNull(PropertyValuationResponseParser.parse("", moshi))
        assertNull(PropertyValuationResponseParser.parse("   ", moshi))
        assertNull(PropertyValuationResponseParser.parse("null", moshi))
        assertNull(PropertyValuationResponseParser.parse("not json", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":509479.25""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""[{"model":"rf","prediction":509479.25}]""", moshi))
    }

    @Test
    fun parse_missingOrNullFields_failsClosed() {
        assertNull(PropertyValuationResponseParser.parse("""{}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf"}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"prediction":509479.25}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":null,"prediction":509479.25}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":null}""", moshi))
    }

    @Test
    fun parse_wrongModel_failsClosed() {
        assertNull(PropertyValuationResponseParser.parse("""{"model":"xgb","prediction":509479.25}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"","prediction":509479.25}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"RF","prediction":509479.25}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":123,"prediction":509479.25}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":true,"prediction":509479.25}""", moshi))
    }

    @Test
    fun parse_numericStringOrBooleanPrediction_failsClosed() {
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":"509479.25"}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":true}""", moshi))
        assertNull(PropertyValuationResponseParser.parse("""{"model":"rf","prediction":false}""", moshi))
    }
}
