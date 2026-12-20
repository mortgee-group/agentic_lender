package com.mortgee.al_mobile.data.network

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST

fun interface PropertyValuationApi {
    @POST("property-valuations")
    suspend fun estimate(
        @Header("Authorization") bearer: String,
        @Body request: PropertyValuationRequestDto,
    ): Response<ResponseBody>
}
