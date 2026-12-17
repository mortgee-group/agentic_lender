package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.MessagingApi
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.model.MessagingContactsDto
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import retrofit2.HttpException

fun interface MessagingContactsRepository {
    suspend fun contacts(key: SessionKey, applicationId: String): MessagingContactsResult
}

sealed interface MessagingContactsResult {
    data class Loaded(val data: MessagingContactsDto) : MessagingContactsResult
    data object SignInRequired : MessagingContactsResult
    data object Stale : MessagingContactsResult
    data object Unavailable : MessagingContactsResult
    data object TransientFailure : MessagingContactsResult
}

class ApiMessagingContactsRepository internal constructor(
    private val api: MessagingApi,
    private val seam: PrivateTokenSeam,
    private val owner: SessionOwner,
) : MessagingContactsRepository {
    @Inject
    constructor(client: ApiClient, seam: PrivateTokenSeam, owner: SessionOwner) :
        this(client.createService<MessagingApi>(), seam, owner)

    override suspend fun contacts(key: SessionKey, applicationId: String): MessagingContactsResult {
        currentCoroutineContext().ensureActive()
        sessionFailure(key)?.let { return it }

        val result = seam.executePrivate(key, isMutation = false) { token ->
            val response = api.contacts(applicationId, "Bearer $token")
            currentCoroutineContext().ensureActive()
            if (!response.isSuccessful) throw HttpException(response)
            response.body()
        }

        currentCoroutineContext().ensureActive()
        val failure = result.exceptionOrNull()
        if (failure is CancellationException) throw failure
        if (failure is PrivateTokenException.TokenFetchFailed && failure.cause is CancellationException) {
            throw failure.cause
        }
        sessionFailure(key)?.let { return it }
        return when (failure) {
            null -> {
                val data = result.getOrNull()
                if (data != null && data.applicationId == applicationId) {
                    MessagingContactsResult.Loaded(data)
                } else {
                    MessagingContactsResult.Unavailable
                }
            }
            is PrivateTokenException.NoActiveSession -> MessagingContactsResult.SignInRequired
            is PrivateTokenException.StaleSession -> MessagingContactsResult.Stale
            is HttpException -> when (failure.code()) {
                401 -> MessagingContactsResult.SignInRequired
                408, 429, in 500..599 -> MessagingContactsResult.TransientFailure
                else -> MessagingContactsResult.Unavailable
            }
            else -> MessagingContactsResult.TransientFailure
        }
    }

    private fun sessionFailure(key: SessionKey): MessagingContactsResult? =
        when (owner.currentKey) {
            null -> MessagingContactsResult.SignInRequired
            key -> null
            else -> MessagingContactsResult.Stale
        }
}
