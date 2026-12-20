package com.mortgee.al_mobile.di

import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.PropertyValuationApi
import com.mortgee.al_mobile.data.repository.ApiPropertyValuationRepository
import com.mortgee.al_mobile.data.session.SessionOwner
import com.squareup.moshi.Moshi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.BufferedSink

private const val VALUATION_READ_TIMEOUT_SECONDS = 45L
private const val VALUATION_CALL_TIMEOUT_SECONDS = 60L

@Module
@InstallIn(SingletonComponent::class)
object PropertyValuationModule {

    @Provides
    @Singleton
    fun providePropertyValuationRepository(
        apiClient: ApiClient,
        client: OkHttpClient,
        seam: PrivateTokenSeam,
        sessionOwner: SessionOwner,
        moshi: Moshi,
    ): ApiPropertyValuationRepository {
        val baseRetrofit = apiClient.retrofit
        require(baseRetrofit.baseUrl().isHttps) {
            "Property valuation requests require an HTTPS ALCore base URL."
        }
        val api = baseRetrofit
            .newBuilder()
            .client(valuationHttpClient(client))
            .build()
            .create(PropertyValuationApi::class.java)
        return ApiPropertyValuationRepository(api, seam, sessionOwner, moshi)
    }
}

internal fun valuationHttpClient(client: OkHttpClient): OkHttpClient =
    client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .readTimeout(VALUATION_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(VALUATION_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .addInterceptor(OneShotRequestBodyInterceptor)
        .build()

private object OneShotRequestBodyInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
        val original = chain.request()
        val body = original.body
        val request = if (body != null && !body.isOneShot()) {
            original.newBuilder()
                .method(original.method, OneShotRequestBody(body))
                .build()
        } else {
            original
        }
        return chain.proceed(request)
    }
}

private class OneShotRequestBody(
    private val delegate: RequestBody,
) : RequestBody() {
    override fun contentType(): MediaType? = delegate.contentType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        delegate.writeTo(sink)
    }
}
