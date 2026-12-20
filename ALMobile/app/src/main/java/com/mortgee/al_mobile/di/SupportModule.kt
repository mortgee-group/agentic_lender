package com.mortgee.al_mobile.di

import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.SupportFeedbackApi
import com.mortgee.al_mobile.data.repository.SupportFeedbackRepository
import com.mortgee.al_mobile.data.session.SessionOwner
import com.squareup.moshi.Moshi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SupportModule {
    @Provides
    @Singleton
    fun provideSupportFeedbackRepository(
        client: ApiClient,
        moshi: Moshi,
        seam: PrivateTokenSeam,
        owner: SessionOwner,
    ): SupportFeedbackRepository = SupportFeedbackRepository(
        api = SupportFeedbackApi.create(client.retrofit, moshi, seam),
        seam = seam,
        owner = owner,
    )
}
