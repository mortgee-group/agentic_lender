package com.mortgee.al_mobile.di

import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.ConversationSendApi
import com.mortgee.al_mobile.data.network.ConversationStartApi
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.repository.ConversationReadRepository
import com.mortgee.al_mobile.data.repository.ConversationSendRepository
import com.mortgee.al_mobile.data.repository.ConversationStartRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
object ConversationModule {

    @Provides
    @Singleton
    fun provideConversationReadRepository(
        apiClient: ApiClient,
        seam: PrivateTokenSeam,
    ): ConversationReadRepository = ConversationReadRepository(apiClient, seam)

    @Provides
    @Singleton
    fun provideConversationStartRepository(
        apiClient: ApiClient,
        okHttpClient: OkHttpClient,
        seam: PrivateTokenSeam,
    ): ConversationStartRepository = ConversationStartRepository(
        api = ConversationStartApi.create(apiClient.retrofit, okHttpClient),
        seam = seam,
    )

    @Provides
    @Singleton
    fun provideConversationSendRepository(
        apiClient: ApiClient,
        seam: PrivateTokenSeam,
    ): ConversationSendRepository = ConversationSendRepository(
        api = ConversationSendApi.create(apiClient.retrofit),
        seam = seam,
    )
}
