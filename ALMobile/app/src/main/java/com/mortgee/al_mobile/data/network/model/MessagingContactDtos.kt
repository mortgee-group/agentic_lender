package com.mortgee.al_mobile.data.network.model

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = false)
data class MessagingContactsDto(
    val applicationId: String,
    val contacts: List<MessagingContactDto>,
)

@JsonClass(generateAdapter = false)
data class MessagingContactDto(
    val uid: String,
    val displayName: String,
    val role: String,
    val conversationType: String,
)
