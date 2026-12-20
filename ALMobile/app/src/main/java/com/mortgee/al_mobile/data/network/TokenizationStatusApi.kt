package com.mortgee.al_mobile.data.network

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Streaming

/** Minimal read-only contract; token identifiers, addresses, hashes and timestamps
 * are intentionally not decoded or retained. Status remains a raw server string. */
internal data class TokenizationStatusDto(
    val applicationId: String,
    val status: String,
)

internal fun interface TokenizationStatusApi {
    suspend fun get(bearer: String, applicationId: String): Response<TokenizationStatusDto>

    companion object {
        /** Preserve the supplied Retrofit's trusted origin, client and private request interceptor. */
        fun create(retrofit: Retrofit): TokenizationStatusApi {
            val service = retrofit.create(TokenizationStatusWireApi::class.java)
            return TokenizationStatusApi { bearer, applicationId ->
                val response = service.get(bearer, applicationId)
                if (response.isSuccessful) {
                    val body = response.body() ?: throw JsonDataException("Missing tokenization status response")
                    val value = body.use { raw ->
                        if (response.code() != 200) throw JsonDataException("Unexpected tokenization status response")
                        decodeTokenizationStatus(JsonReader.of(raw.source()))
                    }
                    Response.success(value, response.raw())
                } else {
                    // Preserve HTTP status for the private token seam; do not retain raw error details.
                    response.errorBody()?.close()
                    Response.error("".toResponseBody(), response.raw())
                }
            }
        }
    }
}

private interface TokenizationStatusWireApi {
    @Streaming
    @GET("applications/{application_id}/tokenization")
    suspend fun get(
        @Header("Authorization") bearer: String,
        @Path("application_id") applicationId: String,
    ): Response<ResponseBody>
}

/** Moshi normally coerces a numeric token into String. Required fields in this
 * contract must actually be JSON strings, and irrelevant metadata is skipped. */
private fun decodeTokenizationStatus(reader: JsonReader): TokenizationStatusDto {
    reader.beginObject()
    var applicationId: String? = null
    var status: String? = null
    while (reader.hasNext()) {
        when (reader.nextName()) {
            "applicationId" -> {
                if (applicationId != null || reader.peek() != JsonReader.Token.STRING)
                    throw JsonDataException("Invalid applicationId")
                applicationId = reader.nextString().takeIf { it.isNotBlank() }
                    ?: throw JsonDataException("Missing applicationId")
            }
            "status" -> {
                if (status != null || reader.peek() != JsonReader.Token.STRING)
                    throw JsonDataException("Invalid tokenization status")
                status = reader.nextString().takeIf { it.isNotBlank() }
                    ?: throw JsonDataException("Missing tokenization status")
            }
            else -> reader.skipValue()
        }
    }
    reader.endObject()
    if (reader.peek() != JsonReader.Token.END_DOCUMENT) throw JsonDataException("Invalid tokenization status document")
    return TokenizationStatusDto(
        applicationId ?: throw JsonDataException("Missing applicationId"),
        status ?: throw JsonDataException("Missing tokenization status"),
    )
}
