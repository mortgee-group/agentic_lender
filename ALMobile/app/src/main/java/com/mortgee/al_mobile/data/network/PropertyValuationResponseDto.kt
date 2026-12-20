package com.mortgee.al_mobile.data.network

import com.squareup.moshi.JsonClass
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.io.IOException

@JsonClass(generateAdapter = false)
data class PropertyValuationResponseDto(
    val model: String,
    val prediction: Double,
)

object PropertyValuationResponseParser {
    const val SUPPORTED_MODEL: String = "rf"

    private val mapType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        Any::class.java,
    )

    fun parse(rawJson: String?, moshi: Moshi): PropertyValuationResponseDto? {
        if (rawJson.isNullOrBlank()) {
            return null
        }

        val rawMap = try {
            moshi.adapter<Map<String, Any?>>(mapType).fromJson(rawJson)
        } catch (ignored: JsonDataException) {
            return null
        } catch (ignored: IOException) {
            return null
        } ?: return null

        val model = rawMap["model"] as? String ?: return null
        if (model != SUPPORTED_MODEL) {
            return null
        }

        val predictionNumber = rawMap["prediction"] as? Number ?: return null
        val prediction = predictionNumber.toDouble()
        if (!prediction.isFinite() || prediction <= 0.0) {
            return null
        }

        return PropertyValuationResponseDto(
            model = model,
            prediction = prediction,
        )
    }
}
