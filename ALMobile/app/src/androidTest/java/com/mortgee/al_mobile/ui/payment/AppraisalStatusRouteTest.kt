package com.mortgee.al_mobile.ui.payment

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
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
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.DefaultPrivateTokenSeam
import com.mortgee.al_mobile.data.network.AppraisalPaymentOperation
import com.mortgee.al_mobile.data.network.AppraisalPaymentSnapshot
import com.mortgee.al_mobile.data.repository.AppraisalRepositoryOutcome
import com.mortgee.al_mobile.data.repository.LoanApplicationRepository
import com.mortgee.al_mobile.data.repository.LoanSubmitResult
import com.mortgee.al_mobile.data.session.CompletedSessionStorage
import com.mortgee.al_mobile.data.session.DefaultSessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.loan.ApplicationStatusViewModel
import com.mortgee.al_mobile.ui.loan.BorrowerContactsLifecycleViewModel
import com.mortgee.al_mobile.ui.loan.LoanApplicationRoute
import com.mortgee.al_mobile.ui.loan.LoanApplicationViewModel
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionViewModel
import com.mortgee.al_mobile.ui.messaging.ConversationStartViewModel
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import com.mortgee.al_mobile.ui.reviews.ReviewRouteViewModel
import com.mortgee.al_mobile.ui.note.TokenizationNoteRouteViewModel
import com.mortgee.al_mobile.ui.support.SupportViewModel
import com.mortgee.al_mobile.di.NetworkModule
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppraisalStatusRouteTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun ownedAppliedRowOpensAuthoritativePaidStatusThenReturnsWithoutDuplicateRequest() {
        val auth = object : AuthAdapter {
            override val currentUid: String? get() = null
            override suspend fun signIn(email: String, password: String): AuthResult = error("Unused")
            override suspend fun createAccount(email: String, password: String): AuthResult = error("Unused")
            override suspend fun signOut() = true
            override suspend fun getToken(uid: String, forceRefresh: Boolean): Result<String> = error("No live credentials")
        }
        val storage = object : CompletedSessionStorage {
            override suspend fun saveCompletedUid(uid: String) = true
            override suspend fun getCompletedUid(): String? = null
            override suspend fun clearCompletedUid() = true
        }
        val sessionOwner = DefaultSessionOwner(storage, auth)
        runBlocking {
            val attempt = checkNotNull(sessionOwner.startSignInAttempt())
            check(sessionOwner.commitSession(attempt, "fixture", "fixture@example.invalid", BackendRole.BORROWER))
        }
        val session = sessionOwner.sessionState.value as SessionState.Authenticated
        val sessions = sessionOwner.sessionState
        val calls = mutableListOf<AppraisalPaymentOperation>()
        val store = ViewModelStore()
        val fixtureClient = OkHttpClient.Builder().addInterceptor { error("No HTTP traffic expected") }.build()
        val retrofit = Retrofit.Builder().baseUrl("https://fixture.invalid/").client(fixtureClient)
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi())).build()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
                LoanApplicationViewModel::class.java -> LoanApplicationViewModel(
                    LoanApplicationRepository { _, _ -> LoanSubmitResult.NotSent }, sessions) as T
                ApplicationStatusViewModel::class.java -> ApplicationStatusViewModel(
                    fetch = { Result.success(listOf(
                        ApplicationStatusDto("mine", "APPLIED", rawBorrowerId = session.uid),
                        ApplicationStatusDto("foreign", "APPLIED", rawBorrowerId = "other"),
                        ApplicationStatusDto("closed", "CLOSED", rawBorrowerId = session.uid),
                    )) },
                    sessions = sessions,
                ) as T
                BorrowerContactsLifecycleViewModel::class.java -> BorrowerContactsLifecycleViewModel(sessions) as T
                ConversationStartViewModel::class.java -> ConversationStartViewModel { _, _, _ -> error("Unused") } as T
                BorrowerConversationSelectionViewModel::class.java -> BorrowerConversationSelectionViewModel(
                    sessions, { _, _ -> error("Unused") }) as T
                ReviewRouteViewModel::class.java -> ReviewRouteViewModel(
                    ApiClient(retrofit), DefaultPrivateTokenSeam(sessionOwner, auth, "https://fixture.invalid/"),
                    sessionOwner,
                ) as T
                SupportViewModel::class.java -> SupportViewModel(sessions) { _, _ ->
                    error("No support submission expected")
                } as T
                TokenizationNoteRouteViewModel::class.java -> TokenizationNoteRouteViewModel(
                    sessions, { _, _ -> error("No note read expected") },
                ) as T
                AppraisalPaymentRouteViewModel::class.java -> AppraisalPaymentRouteViewModel(
                    sessions, { scope, op, guard ->
                        assertTrue(guard(scope))
                        assertEquals("mine", scope.applicationId)
                        assertEquals(AppraisalPaymentOperation.STATUS, op)
                        calls += op
                        AppraisalRepositoryOutcome.Accepted(scope, op, AppraisalPaymentSnapshot(
                            scope.applicationId, "PAID", 1375L, "eur", "pi_example", "2026-12-20T12:00:00Z"), null)
                    }, approvedSandboxKey = null,
                ) as T
                else -> error("Unexpected ViewModel: $modelClass")
            }
        }
        val provider = ViewModelProvider(store, factory)
        val loan = provider[LoanApplicationViewModel::class.java]
        provider[ApplicationStatusViewModel::class.java]
        provider[BorrowerContactsLifecycleViewModel::class.java]
        provider[ConversationStartViewModel::class.java]
        provider[BorrowerConversationSelectionViewModel::class.java]
        val payment = provider[AppraisalPaymentRouteViewModel::class.java]
        provider[ReviewRouteViewModel::class.java]
        provider[SupportViewModel::class.java]
        provider[TokenizationNoteRouteViewModel::class.java]
        val storeOwner = object : ViewModelStoreOwner {
            override val viewModelStore = store
        }
        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalViewModelStoreOwner provides storeOwner) {
                    ALMobileTheme(dynamicColor = false) {
                        LoanApplicationRoute(session, null, viewModel = loan, sessionOwner = sessionOwner,
                            onConversationAuthorized = {})
                    }
                }
            }
            composeRule.onNodeWithText("View applications").performScrollTo().performClick()
            composeRule.onNodeWithContentDescription("Appraisal fee for application mine").performScrollTo()
                .assertIsDisplayed().performClick()
            composeRule.onNodeWithText("Paid — verified by the lender").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Application ID: mine").assertIsDisplayed()
            composeRule.onNodeWithText("Sandbox not configured.", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("Pay appraisal fee").assertDoesNotExist()
            composeRule.runOnIdle { assertEquals(listOf(AppraisalPaymentOperation.STATUS), calls) }
            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            composeRule.onNodeWithText("Your applications").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Contacts for application mine").assertExists()
            composeRule.onNodeWithContentDescription("Appraisal fee for application foreign").assertDoesNotExist()
            composeRule.onNodeWithContentDescription("Appraisal fee for application closed").assertDoesNotExist()
            composeRule.runOnIdle {
                assertNull(payment.selection.current.value)
                assertNull(payment.controller.owner.state.value.scope)
                assertEquals(1, calls.size)
            }
        } finally {
            composeRule.runOnIdle { store.clear() }
        }
    }
}
