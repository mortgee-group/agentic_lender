package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.network.PrivateTokenException.NoActiveSession
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.PropertyValuationApi
import com.mortgee.al_mobile.data.network.PropertyValuationRequestDto
import com.mortgee.al_mobile.data.network.PropertyValuationResponseParser
import com.mortgee.al_mobile.data.network.PrivateTokenException.StaleSession
import com.mortgee.al_mobile.data.network.PrivateTokenException.TokenFetchFailed
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.squareup.moshi.Moshi
import java.io.IOException
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException

sealed interface PropertyValuationResult {
    data class Success(val owner: SessionKey, val estimateEur: Double) : PropertyValuationResult
    data object Invalid : PropertyValuationResult
    data object Unauthenticated : PropertyValuationResult
    data object Stale : PropertyValuationResult
    data object Denied : PropertyValuationResult
    data object Retryable : PropertyValuationResult
    data object Unavailable : PropertyValuationResult
}

class ApiPropertyValuationRepository(
    private val api: PropertyValuationApi,
    private val seam: PrivateTokenSeam,
    private val sessionOwner: SessionOwner,
    private val moshi: Moshi,
) {
    suspend fun estimate(
        key: SessionKey,
        request: PropertyValuationRequestDto,
    ): PropertyValuationResult {
        checkSession(key)?.let { return it }

        val seamResult = seam.executePrivate(
            entryKey = key,
            isMutation = true,
        ) { token ->
            checkSession(key)?.let { return@executePrivate it }
            val response = api.estimate("Bearer $token", request)
            val rawBody = try {
                if (!response.isSuccessful) {
                    throw HttpException(response)
                }
                if (response.code() != 200) {
                    return@executePrivate PropertyValuationResult.Unavailable
                }
                response.body()?.string()
            } finally {
                try {
                    response.body()?.close()
                } finally {
                    response.errorBody()?.close()
                }
            }
            val parsed = PropertyValuationResponseParser.parse(rawBody, moshi)
                ?: return@executePrivate PropertyValuationResult.Unavailable
            PropertyValuationResult.Success(
                owner = key,
                estimateEur = parsed.prediction,
            )
        }

        val failure = seamResult.exceptionOrNull()
        if (failure != null) {
            rethrowIfCancellation(failure)
            if (failure is StaleSession) {
                return PropertyValuationResult.Stale
            }
        }

        // A 401 legitimately invalidates the captured session. All other retirement is stale.
        if (sessionOwner.sessionState.value !is SessionState.Authenticated) {
            return if (failure is HttpException && failure.code() == 401) {
                PropertyValuationResult.Unauthenticated
            } else {
                PropertyValuationResult.Stale
            }
        }
        checkSession(key)?.let { return it }

        if (failure != null) {
            return mapFailure(failure)
        }
        return seamResult.getOrThrow()
    }

    private fun checkSession(expectedKey: SessionKey): PropertyValuationResult? {
        val state = sessionOwner.sessionState.value
        if (state !is SessionState.Authenticated) {
            return PropertyValuationResult.Unauthenticated
        }
        if (state.key != expectedKey || state.uid != expectedKey.uid) {
            return PropertyValuationResult.Stale
        }
        if (state.role != BackendRole.BORROWER) {
            return PropertyValuationResult.Denied
        }
        return null
    }

    private fun mapFailure(throwable: Throwable): PropertyValuationResult = when (throwable) {
        is StaleSession -> PropertyValuationResult.Stale
        is NoActiveSession -> PropertyValuationResult.Unauthenticated
        is TokenFetchFailed -> {
            if (throwable.cause is IOException) {
                PropertyValuationResult.Retryable
            } else {
                PropertyValuationResult.Unauthenticated
            }
        }
        is HttpException -> when (throwable.code()) {
            401 -> PropertyValuationResult.Unauthenticated
            403 -> PropertyValuationResult.Denied
            422 -> PropertyValuationResult.Invalid
            502, 503 -> PropertyValuationResult.Retryable
            else -> PropertyValuationResult.Unavailable
        }
        is IOException -> PropertyValuationResult.Retryable
        else -> PropertyValuationResult.Unavailable
    }

    private fun rethrowIfCancellation(throwable: Throwable) {
        var current: Throwable? = throwable
        var depth = 0
        while (current != null && depth++ < 16) {
            if (current is CancellationException) throw current
            current = current.cause
        }
    }
}
