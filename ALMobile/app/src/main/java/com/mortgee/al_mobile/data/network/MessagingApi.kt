package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.data.network.model.MessagingContactsDto
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path

interface MessagingApi {
    @GET("applications/{application_id}/contacts")
    suspend fun contacts(
        @Path("application_id") applicationId: String,
        @Header("Authorization") bearer: String,
    ): Response<MessagingContactsDto>
}
