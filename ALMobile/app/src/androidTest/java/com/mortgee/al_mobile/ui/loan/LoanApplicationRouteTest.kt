package com.mortgee.al_mobile.ui.loan

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.model.LoanField
import com.mortgee.al_mobile.data.ocr.PayslipCapture
import com.mortgee.al_mobile.data.ocr.PayslipPayFrequency
import com.mortgee.al_mobile.data.ocr.PayslipPhotoAnalysisResult
import com.mortgee.al_mobile.data.repository.LoanApplicationRepository
import com.mortgee.al_mobile.data.repository.LoanSubmitResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LoanApplicationRouteTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val targetContext: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun discardConfirmationHidesReadyUntilKeepEditingThenConfirmedDiscardClosesAndAbandonsInFlightReview() {
        val borrowerKey = SessionKey(uid = "borrower-route-1", generation = 1L)
        val borrowerSession = authenticatedBorrower(borrowerKey)
        val sessions = MutableStateFlow<SessionState>(borrowerSession)
        val submitCount = AtomicInteger(0)
        val analyzeCallCount = AtomicInteger(0)
        val firstGate = CompletableDeferred<PayslipPhotoAnalysisResult>()
        val secondGate = CompletableDeferred<PayslipPhotoAnalysisResult>()
        val secondObservedCancel = AtomicBoolean(false)
        val expectedResult = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("3500.00"),
            totalDeductions = BigDecimal("700.00"),
            payFrequency = PayslipPayFrequency.MONTHLY,
        )
        assertEquals(BigDecimal("42000.00"), expectedResult.annualGrossEstimate)

        val firstCapture = createSyntheticCapture()
        val secondCapture = createSyntheticCapture()
        val store = ViewModelStore()

        try {
            val viewModels = createRouteViewModels(
                store = store,
                sessions = sessions,
                repo = LoanApplicationRepository { _, _ ->
                    submitCount.incrementAndGet()
                    LoanSubmitResult.NotSent
                },
                analyzeCapture = {
                    val call = analyzeCallCount.incrementAndGet()
                    if (call == 1) {
                        firstGate.await()
                    } else {
                        try {
                            secondGate.await()
                        } catch (cancelled: CancellationException) {
                            secondObservedCancel.set(true)
                            throw cancelled
                        }
                    }
                },
            )
            val payslipFlow = PayslipCameraFlow(
                cameraViewModel = viewModels.camera,
                reviewViewModel = viewModels.review,
                context = targetContext,
                launchCamera = {},
                currentSessionState = mutableStateOf(borrowerSession),
                cameraErrorOwnerState = mutableStateOf(null),
            )
            val storeOwner = object : ViewModelStoreOwner {
                override val viewModelStore: ViewModelStore = store
            }

            composeRule.setContent {
                CompositionLocalProvider(LocalViewModelStoreOwner provides storeOwner) {
                    ALMobileTheme {
                        LoanApplicationRoute(
                            authenticatedState = borrowerSession,
                            onSignOut = null,
                            viewModel = viewModels.loan,
                            payslipCameraFlow = payslipFlow,
                        )
                    }
                }
            }

            composeRule.runOnIdle {
                viewModels.loan.open(borrowerKey)
                viewModels.loan.edit(borrowerKey, LoanField.INCOME, "55000")
                viewModels.loan.chooseDebt(borrowerKey, true)
                viewModels.loan.edit(borrowerKey, LoanField.DEBT, "12000")
                viewModels.review.submitCapture(borrowerKey, firstCapture)
            }

            composeRule.runOnIdle {
                assertEquals(LoanPhase.EDITING, viewModels.loan.state.value.phase)
                assertTrue(viewModels.loan.state.value.draft.hasUnsavedChanges())
                assertEquals(PayslipReviewState.Reading(owner = borrowerKey), viewModels.review.state.value)
            }

            // Back on a dirty draft opens discard confirmation.
            composeRule.onNodeWithText("Back to account").performClick()
            composeRule.onNodeWithText("Leave this application?").assertIsDisplayed()
            composeRule.onNodeWithText("Discard and leave").assertIsDisplayed()
            composeRule.onNodeWithText("Keep editing").assertIsDisplayed()

            // Completing analysis while discard confirmation is open keeps Ready hidden and unapplied.
            composeRule.runOnIdle {
                firstGate.complete(expectedResult)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                viewModels.review.state.value is PayslipReviewState.Ready
            }

            val readyWhileDiscardOpen = viewModels.review.state.value as PayslipReviewState.Ready
            assertEquals(borrowerKey, readyWhileDiscardOpen.owner)
            assertEquals(expectedResult, readyWhileDiscardOpen.result)

            composeRule.onNodeWithText("Leave this application?").assertIsDisplayed()
            composeRule.onNodeWithText("Review payslip").assertDoesNotExist()
            composeRule.onNodeWithText("Use estimate").assertDoesNotExist()
            composeRule.onNodeWithText("Keep manual entry").assertDoesNotExist()
            assertEquals("55000", viewModels.loan.state.value.draft[LoanField.INCOME])
            assertEquals(true, viewModels.loan.state.value.draft.hasDebt)
            assertEquals("12000", viewModels.loan.state.value.draft[LoanField.DEBT])
            assertEquals(0, submitCount.get())

            // Keep editing retains the dirty draft and reveals the exact same Ready review.
            composeRule.onNodeWithText("Keep editing").performClick()
            composeRule.onNodeWithText("Leave this application?").assertDoesNotExist()
            composeRule.onNodeWithText("Review payslip").assertIsDisplayed()
            composeRule.onNodeWithText("Use estimate").assertIsDisplayed()
            composeRule.onNodeWithText("Keep manual entry").assertIsDisplayed()

            composeRule.runOnIdle {
                assertEquals(LoanPhase.EDITING, viewModels.loan.state.value.phase)
                assertEquals("55000", viewModels.loan.state.value.draft[LoanField.INCOME])
                assertEquals(true, viewModels.loan.state.value.draft.hasDebt)
                assertEquals("12000", viewModels.loan.state.value.draft[LoanField.DEBT])
                assertSame(readyWhileDiscardOpen, viewModels.review.state.value)
            }

            // Normal dismissal consumes Ready without changing income/debt or submitting.
            composeRule.onNodeWithText("Keep manual entry").performClick()
            composeRule.onNodeWithText("Review payslip").assertDoesNotExist()
            composeRule.runOnIdle {
                assertEquals(PayslipReviewState.Idle, viewModels.review.state.value)
                assertEquals("55000", viewModels.loan.state.value.draft[LoanField.INCOME])
                assertEquals(true, viewModels.loan.state.value.draft.hasDebt)
                assertEquals("12000", viewModels.loan.state.value.draft[LoanField.DEBT])
                assertEquals(0, submitCount.get())
            }

            // Start a second waiting analysis, open discard, and confirm discard.
            composeRule.runOnIdle {
                viewModels.review.submitCapture(borrowerKey, secondCapture)
            }
            composeRule.runOnIdle {
                assertEquals(PayslipReviewState.Reading(owner = borrowerKey), viewModels.review.state.value)
            }

            composeRule.onNodeWithText("Back to account").performClick()
            composeRule.onNodeWithText("Leave this application?").assertIsDisplayed()
            composeRule.onNodeWithText("Discard and leave").performClick()

            composeRule.onNodeWithText("Leave this application?").assertDoesNotExist()
            composeRule.onNodeWithText("Review payslip").assertDoesNotExist()
            composeRule.onNodeWithText("Apply for a mortgage").assertIsDisplayed()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                secondObservedCancel.get() && viewModels.review.state.value == PayslipReviewState.Idle
            }

            composeRule.runOnIdle {
                assertEquals(LoanPhase.CLOSED, viewModels.loan.state.value.phase)
                assertEquals(LoanDraft(), viewModels.loan.state.value.draft)
                assertEquals(PayslipReviewState.Idle, viewModels.review.state.value)
                assertFalse(secondCapture.file.exists())
                assertEquals(0, submitCount.get())
            }
        } finally {
            firstCapture.discard()
            secondCapture.discard()
            composeRule.runOnIdle { store.clear() }
        }
    }

    @Test
    fun confirmedDiscardWhileReadyHiddenClosesAndAbandonsPendingReadyWithoutApplyingOrSubmitting() {
        val borrowerKey = SessionKey(uid = "borrower-route-2", generation = 1L)
        val borrowerSession = authenticatedBorrower(borrowerKey)
        val sessions = MutableStateFlow<SessionState>(borrowerSession)
        val submitCount = AtomicInteger(0)
        val gate = CompletableDeferred<PayslipPhotoAnalysisResult>()
        val expectedResult = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("4000.00"),
            totalDeductions = BigDecimal("800.00"),
            payFrequency = PayslipPayFrequency.MONTHLY,
        )

        val capture = createSyntheticCapture()
        val store = ViewModelStore()

        try {
            val viewModels = createRouteViewModels(
                store = store,
                sessions = sessions,
                repo = LoanApplicationRepository { _, _ ->
                    submitCount.incrementAndGet()
                    LoanSubmitResult.NotSent
                },
                analyzeCapture = { gate.await() },
            )
            val payslipFlow = PayslipCameraFlow(
                cameraViewModel = viewModels.camera,
                reviewViewModel = viewModels.review,
                context = targetContext,
                launchCamera = {},
                currentSessionState = mutableStateOf(borrowerSession),
                cameraErrorOwnerState = mutableStateOf(null),
            )
            val storeOwner = object : ViewModelStoreOwner {
                override val viewModelStore: ViewModelStore = store
            }

            composeRule.setContent {
                CompositionLocalProvider(LocalViewModelStoreOwner provides storeOwner) {
                    ALMobileTheme {
                        LoanApplicationRoute(
                            authenticatedState = borrowerSession,
                            onSignOut = null,
                            viewModel = viewModels.loan,
                            payslipCameraFlow = payslipFlow,
                        )
                    }
                }
            }

            composeRule.runOnIdle {
                viewModels.loan.open(borrowerKey)
                viewModels.loan.edit(borrowerKey, LoanField.INCOME, "60000")
                viewModels.loan.chooseDebt(borrowerKey, true)
                viewModels.loan.edit(borrowerKey, LoanField.DEBT, "8500")
                viewModels.review.submitCapture(borrowerKey, capture)
            }

            composeRule.onNodeWithText("Back to account").performClick()
            composeRule.onNodeWithText("Leave this application?").assertIsDisplayed()

            composeRule.runOnIdle {
                gate.complete(expectedResult)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                viewModels.review.state.value is PayslipReviewState.Ready
            }

            composeRule.onNodeWithText("Review payslip").assertDoesNotExist()
            composeRule.onNodeWithText("Discard and leave").performClick()

            composeRule.onNodeWithText("Leave this application?").assertDoesNotExist()
            composeRule.onNodeWithText("Review payslip").assertDoesNotExist()
            composeRule.onNodeWithText("Apply for a mortgage").assertIsDisplayed()

            composeRule.runOnIdle {
                assertEquals(LoanPhase.CLOSED, viewModels.loan.state.value.phase)
                assertEquals(LoanDraft(), viewModels.loan.state.value.draft)
                assertEquals(PayslipReviewState.Idle, viewModels.review.state.value)
                assertEquals(0, submitCount.get())
            }
        } finally {
            capture.discard()
            composeRule.runOnIdle { store.clear() }
        }
    }

    private data class RouteViewModels(
        val loan: LoanApplicationViewModel,
        val status: ApplicationStatusViewModel,
        val camera: PayslipCameraViewModel,
        val review: PayslipReviewViewModel,
    )

    private fun createRouteViewModels(
        store: ViewModelStore,
        sessions: StateFlow<SessionState>,
        repo: LoanApplicationRepository,
        analyzeCapture: suspend (PayslipCapture) -> PayslipPhotoAnalysisResult,
    ): RouteViewModels {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
                LoanApplicationViewModel::class.java -> LoanApplicationViewModel(repo, sessions) as T
                ApplicationStatusViewModel::class.java -> ApplicationStatusViewModel(
                    fetch = { Result.success(emptyList()) },
                    sessions = sessions,
                ) as T
                PayslipCameraViewModel::class.java -> PayslipCameraViewModel(sessions) as T
                PayslipReviewViewModel::class.java -> PayslipReviewViewModel(sessions, analyzeCapture) as T
                else -> error("Unexpected ViewModel class: $modelClass")
            }
        }
        val provider = ViewModelProvider(store, factory)
        return RouteViewModels(
            loan = provider[LoanApplicationViewModel::class.java],
            status = provider[ApplicationStatusViewModel::class.java],
            camera = provider[PayslipCameraViewModel::class.java],
            review = provider[PayslipReviewViewModel::class.java],
        )
    }

    private fun createSyntheticCapture(): PayslipCapture {
        val capture = PayslipCapture.create(targetContext)
        capture.file.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))
        return capture
    }

    private fun authenticatedBorrower(key: SessionKey): SessionState.Authenticated =
        SessionState.Authenticated(
            key = key,
            uid = key.uid,
            email = "${key.uid}@example.test",
            role = BackendRole.BORROWER,
        )
}
