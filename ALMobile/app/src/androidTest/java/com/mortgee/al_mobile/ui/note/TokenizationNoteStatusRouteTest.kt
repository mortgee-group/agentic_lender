package com.mortgee.al_mobile.ui.note

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasText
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
import com.mortgee.al_mobile.data.repository.LoanApplicationRepository
import com.mortgee.al_mobile.data.repository.LoanSubmitResult
import com.mortgee.al_mobile.data.repository.MortgageNoteStatus
import com.mortgee.al_mobile.data.repository.TokenizationReadOutcome
import com.mortgee.al_mobile.data.repository.TokenizationReadScope
import com.mortgee.al_mobile.data.session.CompletedSessionStorage
import com.mortgee.al_mobile.data.session.DefaultSessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.di.NetworkModule
import com.mortgee.al_mobile.ui.loan.ApplicationStatusViewModel
import com.mortgee.al_mobile.ui.loan.BorrowerContactsLifecycleViewModel
import com.mortgee.al_mobile.ui.loan.LoanApplicationRoute
import com.mortgee.al_mobile.ui.loan.LoanApplicationViewModel
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionViewModel
import com.mortgee.al_mobile.ui.messaging.ConversationStartViewModel
import com.mortgee.al_mobile.ui.reviews.ReviewRouteViewModel
import com.mortgee.al_mobile.ui.payment.AppraisalPaymentRouteViewModel
import com.mortgee.al_mobile.ui.support.SupportViewModel
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

@RunWith(AndroidJUnit4::class)
class TokenizationNoteStatusRouteTest {
    @get:Rule val composeRule = createComposeRule()
    private val store = ViewModelStore()
    private lateinit var sessionOwner: DefaultSessionOwner
    private lateinit var note: TokenizationNoteRouteViewModel
    private val reads = mutableListOf<TokenizationReadScope>()

    @After fun cleanup() { composeRule.runOnIdle { store.clear() } }

    private fun show() {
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
        sessionOwner = DefaultSessionOwner(storage, auth)
        runBlocking {
            val attempt = checkNotNull(sessionOwner.startSignInAttempt())
            check(sessionOwner.commitSession(attempt, "fixture", "fixture@example.invalid", BackendRole.BORROWER))
        }
        val session = sessionOwner.sessionState.value as SessionState.Authenticated
        val sessions = sessionOwner.sessionState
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
                AppraisalPaymentRouteViewModel::class.java -> AppraisalPaymentRouteViewModel(
                    sessions, { _, _, _ -> error("No appraisal payment request expected") },
                    approvedSandboxKey = null,
                ) as T
                TokenizationNoteRouteViewModel::class.java -> TokenizationNoteRouteViewModel(
                    sessions, { scope, guard ->
                        assertTrue(guard(scope))
                        assertEquals("mine", scope.applicationId)
                        reads += scope
                        TokenizationReadOutcome.Current(scope,
                            if (reads.size == 1) MortgageNoteStatus.NOT_RETURNED else MortgageNoteStatus.COMPLETED_STORED)
                    }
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
        provider[ReviewRouteViewModel::class.java]
        provider[SupportViewModel::class.java]
        provider[AppraisalPaymentRouteViewModel::class.java]
        note = provider[TokenizationNoteRouteViewModel::class.java]
        val storeOwner = object : ViewModelStoreOwner {
            override val viewModelStore = store
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides storeOwner) {
                ALMobileTheme(dynamicColor = false) {
                    LoanApplicationRoute(session, null, viewModel = loan, sessionOwner = sessionOwner,
                        onConversationAuthorized = {})
                }
            }
        }
    }

    private fun openNote() {
        composeRule.onNodeWithText("View applications").performScrollTo().performClick()
        composeRule.onNodeWithContentDescription("Digital loan note for application foreign").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Digital loan note for application mine").performScrollTo()
            .assertIsDisplayed().performClick()
        composeRule.onNodeWithText("No note record returned.").performScrollTo().assertIsDisplayed()
    }

    @Test fun ownedAppliedRowCanShowNoRecordRefreshAndBackWithoutChangingLoanStatus() {
        show()
        openNote()
        composeRule.onNodeWithText("Application ID: mine").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, reads.size) }
        composeRule.onNodeWithText("Refresh note status").performScrollTo().performClick()
        composeRule.onNodeWithText("Completed note record").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("does not independently verify the blockchain", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Back").performScrollTo().performClick()
        composeRule.onNodeWithText("Your applications").assertIsDisplayed()
        composeRule.onNode(hasText("Submitted") and hasAnySibling(hasText("Application ID: mine")))
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Contacts for application mine").assertExists()
        composeRule.onNodeWithContentDescription("Digital loan note for application closed").performScrollTo().assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(2, reads.size)
            assertNull(note.hostSelection.current.value)
            assertNull(note.controller.owner.state.value.selection)
        }
    }

    @Test fun invalidatedBorrowerSessionClosesNoteAndHidesPrivateStatus() {
        show()
        openNote()
        composeRule.runOnIdle { runBlocking { sessionOwner.invalidateSession() } }
        composeRule.onNodeWithText("No note record returned.").assertDoesNotExist()
        composeRule.onNodeWithText("Refresh note status").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(1, reads.size)
            assertNull(note.hostSelection.current.value)
            assertNull(note.controller.owner.state.value.selection)
        }
    }
}
