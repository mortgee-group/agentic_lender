package com.mortgee.al_mobile.ui.loan

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.data.auth.AuthAdapter
import com.mortgee.al_mobile.data.auth.AuthResult
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.PropertyValuationApi
import com.mortgee.al_mobile.data.network.DefaultPrivateTokenSeam
import com.mortgee.al_mobile.data.repository.LoanApplicationRepository
import com.mortgee.al_mobile.data.repository.ApiPropertyValuationRepository
import com.mortgee.al_mobile.data.session.CompletedSessionStorage
import com.mortgee.al_mobile.data.session.DefaultSessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.di.NetworkModule
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionViewModel
import com.mortgee.al_mobile.ui.messaging.ConversationStartViewModel
import com.mortgee.al_mobile.ui.note.TokenizationNoteRouteViewModel
import com.mortgee.al_mobile.ui.reviews.ReviewDraft
import com.mortgee.al_mobile.ui.reviews.ReviewRouteViewModel
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import com.mortgee.al_mobile.ui.support.SupportViewModel
import com.mortgee.al_mobile.ui.payment.AppraisalPaymentRouteViewModel
import com.mortgee.al_mobile.ui.valuation.PropertyValuationViewModel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

@RunWith(AndroidJUnit4::class)
class ReviewLandingRouteTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun borrowerEntryBackAndSessionGenerationChangeKeepDraftScoped() {
        val auth = object : AuthAdapter {
            override val currentUid: String? get() = error("No SDK lookup expected")
            override suspend fun signIn(email: String, password: String): AuthResult = error("Unused")
            override suspend fun createAccount(email: String, password: String): AuthResult = error("Unused")
            override suspend fun signOut() = true
            override suspend fun getToken(uid: String, forceRefresh: Boolean): Result<String> =
                error("No token or submission expected")
        }
        val storage = object : CompletedSessionStorage {
            override suspend fun saveCompletedUid(uid: String) = true
            override suspend fun getCompletedUid(): String? = null
            override suspend fun clearCompletedUid() = true
        }
        val sessionOwner = DefaultSessionOwner(storage, auth)
        suspend fun establish(): SessionState.Authenticated {
            val attempt = checkNotNull(sessionOwner.startSignInAttempt())
            check(sessionOwner.commitSession(attempt, "fixture", "fixture@example.invalid", BackendRole.BORROWER))
            return sessionOwner.sessionState.value as SessionState.Authenticated
        }
        var authState by mutableStateOf(runBlocking { establish() })
        val firstKey = authState.key
        val store = ViewModelStore()
        val sessions = sessionOwner.sessionState
        val fixtureClient = OkHttpClient.Builder().addInterceptor { error("No HTTP traffic expected") }.build()
        val retrofit = Retrofit.Builder().baseUrl("https://fixture.invalid/").client(fixtureClient)
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi())).build()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
                LoanApplicationViewModel::class.java -> LoanApplicationViewModel(
                    LoanApplicationRepository { _, _ -> error("No loan submission expected") }, sessions,
                ) as T
                ApplicationStatusViewModel::class.java -> ApplicationStatusViewModel(
                    fetch = { error("No status request expected") }, sessions = sessions,
                ) as T
                BorrowerContactsLifecycleViewModel::class.java -> BorrowerContactsLifecycleViewModel(sessions) as T
                BorrowerConversationThreadLifecycleViewModel::class.java ->
                    BorrowerConversationThreadLifecycleViewModel(sessions) as T
                ConversationStartViewModel::class.java -> ConversationStartViewModel { _, _, _ ->
                    error("No conversation request expected")
                } as T
                BorrowerConversationSelectionViewModel::class.java -> BorrowerConversationSelectionViewModel(
                    sessions, getMetadata = { _, _ -> error("No conversation metadata expected") },
                ) as T
                TokenizationNoteRouteViewModel::class.java -> TokenizationNoteRouteViewModel(
                    sessions, { _, _ -> error("No note read expected") },
                ) as T
                ReviewRouteViewModel::class.java -> ReviewRouteViewModel(
                    ApiClient(retrofit), DefaultPrivateTokenSeam(sessionOwner, auth, "https://fixture.invalid/"),
                    sessionOwner,
                ) as T
                PropertyValuationViewModel::class.java -> PropertyValuationViewModel(
                    sessionOwner,
                    ApiPropertyValuationRepository(
                        retrofit.create(PropertyValuationApi::class.java),
                        DefaultPrivateTokenSeam(sessionOwner, auth, "https://fixture.invalid/"),
                        sessionOwner,
                        NetworkModule.provideMoshi(),
                    ),
                ) as T
                AppraisalPaymentRouteViewModel::class.java -> AppraisalPaymentRouteViewModel(
                    sessions, { _, _, _ -> error("No appraisal payment request expected") },
                    approvedSandboxKey = null,
                ) as T
                SupportViewModel::class.java -> SupportViewModel(sessions) { _, _ ->
                    error("No support submission expected")
                } as T
                else -> error("Unexpected ViewModel: $modelClass")
            }
        }
        val provider = ViewModelProvider(store, factory)
        val loan = provider[LoanApplicationViewModel::class.java]
        provider[ApplicationStatusViewModel::class.java]
        provider[BorrowerContactsLifecycleViewModel::class.java]
        provider[BorrowerConversationThreadLifecycleViewModel::class.java]
        provider[ConversationStartViewModel::class.java]
        provider[BorrowerConversationSelectionViewModel::class.java]
        provider[TokenizationNoteRouteViewModel::class.java]
        val review = provider[ReviewRouteViewModel::class.java]
        provider[PropertyValuationViewModel::class.java]
        val support = provider[SupportViewModel::class.java]
        provider[AppraisalPaymentRouteViewModel::class.java]
        val storeOwner = object : ViewModelStoreOwner { override val viewModelStore = store }

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalViewModelStoreOwner provides storeOwner) {
                    ALMobileTheme(dynamicColor = false) {
                        LoanApplicationRoute(authenticatedState = authState, onSignOut = null,
                            viewModel = loan, sessionOwner = sessionOwner)
                    }
                }
            }
            // Exercise the real host, not only a standalone support screen.
            composeRule.onNodeWithText("Support").performScrollTo().performClick()
            composeRule.onNodeWithText("Subject (required)").assertExists()
            composeRule.onNodeWithText("Check property value").assertDoesNotExist()
            composeRule.onNodeWithText("Rate our service").assertDoesNotExist()
            composeRule.onNodeWithContentDescription("Back").performClick()
            composeRule.onNodeWithText("Check property value").performScrollTo().performClick()
            composeRule.onNodeWithText("Property valuation").assertIsDisplayed()
            composeRule.onNodeWithTag("valuation_back").performScrollTo().performClick()
            composeRule.onNodeWithText("Rate our service").performScrollTo().performClick()
            composeRule.onNodeWithText("Submit review").performScrollTo().assertIsDisplayed()
            composeRule.runOnIdle {
                review.draftOwner.selectRating(firstKey, 5)
                review.draftOwner.setComment(firstKey, "Synthetic draft")
            }
            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            composeRule.onNodeWithText("Discard review draft?").assertIsDisplayed()
            composeRule.onNodeWithText("Discard and leave").performClick()
            composeRule.onNodeWithText("Rate our service").performScrollTo().assertIsDisplayed()
            composeRule.runOnIdle { assertEquals(ReviewDraft(owner = firstKey), review.draftOwner.state.value) }

            // The same authenticated landing can open exactly one auxiliary destination.
            composeRule.onNodeWithText("Check property value").performScrollTo().performClick()
            composeRule.onNodeWithText("Property valuation").assertIsDisplayed()
            composeRule.onNodeWithText("Submit review").assertDoesNotExist()
            composeRule.onNodeWithTag("valuation_back").performScrollTo().performClick()
            composeRule.onNodeWithText("Rate our service").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Check property value").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Property valuation").assertDoesNotExist()
            composeRule.runOnIdle { assertEquals(ReviewDraft(owner = firstKey), review.draftOwner.state.value) }

            composeRule.onNodeWithText("Rate our service").performScrollTo().performClick()
            composeRule.runOnIdle {
                review.draftOwner.selectRating(firstKey, 4)
                review.draftOwner.setComment(firstKey, "Old private fixture")
                runBlocking { sessionOwner.invalidateSession() }
            }
            composeRule.onNodeWithText("Submit review").assertDoesNotExist()
            composeRule.onNodeWithText("Rate our service").assertDoesNotExist()
            composeRule.runOnIdle { authState = runBlocking { establish() } }
            composeRule.onNodeWithText("Rate our service").performScrollTo().performClick()
            composeRule.onNodeWithText("Submit review").performScrollTo().assertIsDisplayed()
            composeRule.runOnIdle {
                assertNotEquals(firstKey, authState.key)
                assertEquals(ReviewDraft(owner = authState.key), review.draftOwner.state.value)
                assertEquals(LoanPhase.CLOSED, loan.state.value.phase)
            }
            // The replacement owner can access both routes, but loses the valuation
            // destination immediately if that session retires.
            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            composeRule.onNodeWithText("Check property value").performScrollTo().performClick()
            composeRule.onNodeWithText("Property valuation").assertIsDisplayed()
            composeRule.runOnIdle { runBlocking { sessionOwner.invalidateSession() } }
            composeRule.onNodeWithText("Property valuation").assertDoesNotExist()
            composeRule.onNodeWithText("Check property value").assertDoesNotExist()
            composeRule.onNodeWithText("Rate our service").assertDoesNotExist()
            composeRule.runOnIdle { authState = runBlocking { establish() } }
            composeRule.onNodeWithText("Check property value").performScrollTo().performClick()
            composeRule.onNodeWithText("Property valuation").assertIsDisplayed()
            composeRule.onNodeWithTag("valuation_back").performScrollTo().performClick()
            composeRule.onNodeWithText("Rate our service").performScrollTo().assertIsDisplayed()

            // The retained support draft is scoped to the current session, even
            // when the shared destination gate is cleared on account invalidation.
            composeRule.onNodeWithText("Support").performScrollTo().performClick()
            composeRule.onNodeWithText("Subject (required)").assertExists()
            composeRule.runOnIdle {
                val owner = authState.key
                support.edit(owner, support.state.value, "Synthetic", "Old support fixture")
                assertTrue(support.state.value.dirty)
                runBlocking { sessionOwner.invalidateSession() }
            }
            composeRule.onNodeWithText("Old support fixture").assertDoesNotExist()
            composeRule.onNodeWithText("Support").assertDoesNotExist()
            composeRule.onNodeWithText("Rate our service").assertDoesNotExist()
            composeRule.onNodeWithText("Check property value").assertDoesNotExist()
            composeRule.runOnIdle { authState = runBlocking { establish() } }
            composeRule.onNodeWithText("Support").performScrollTo().performClick()
            composeRule.onNodeWithText("Subject (required)").assertExists()
            composeRule.runOnIdle {
                assertEquals(authState.key, support.state.value.owner)
                assertFalse(support.state.value.dirty)
            }
            composeRule.onNodeWithContentDescription("Back").performClick()
            composeRule.onNodeWithText("Rate our service").performScrollTo().assertIsDisplayed()
        } finally {
            composeRule.runOnIdle { store.clear() }
        }
    }
}
