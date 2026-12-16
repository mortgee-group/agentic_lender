package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.ApplicationStatusApi
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.session.SessionKey
import java.io.IOException
import javax.inject.Inject
import retrofit2.HttpException

class ApplicationStatusRepository @Inject constructor(
    apiClient: ApiClient,
    private val seam: PrivateTokenSeam,
) {
    private val api: ApplicationStatusApi = apiClient.createService<ApplicationStatusApi>()

    suspend fun list(key: SessionKey): Result<List<ApplicationStatusDto>> {
        return seam.executePrivate(key, isMutation = false) { token ->
            val response = api.list("Bearer $token")
            if (!response.isSuccessful) {
                throw HttpException(response)
            }
            response.body() ?: throw IOException("Missing application status response body")
        }
    }
}
