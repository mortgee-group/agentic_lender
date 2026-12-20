package com.mortgee.al_mobile.data.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header

enum class ApprovalLikelihood {
    HIGH,
    MEDIUM,
    LOW,
}

@JsonClass(generateAdapter = false)
data class ApplicationStatusDto(
    val applicationId: String,
    val lifecycleStatus: String,
    val underwriterDecision: String? = null,
    @Json(name = "borrowerId") internal val rawBorrowerId: Any? = null,
    @Json(name = "estimatedLTV") val estimatedLtv: Double? = null,
    @Json(name = "DTI") val dti: Double? = null,
    @Json(name = "approvalLikelihood") private val rawApprovalLikelihood: Any? = null,
) {
    val borrowerId: String? get() = rawBorrowerId as? String

    val approvalLikelihood: ApprovalLikelihood?
        get() = when (rawApprovalLikelihood as? String) {
            "High" -> ApprovalLikelihood.HIGH
            "Medium" -> ApprovalLikelihood.MEDIUM
            "Low" -> ApprovalLikelihood.LOW
            else -> null
        }
}

interface ApplicationStatusApi {
    @GET("applications")
    suspend fun list(
        @Header("Authorization") bearer: String,
    ): Response<List<ApplicationStatusDto>>
}
