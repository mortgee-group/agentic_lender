package com.mortgee.al_mobile.ui.loan

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.ocr.PayslipCapture
import com.mortgee.al_mobile.data.ocr.PayslipPayFrequency
import com.mortgee.al_mobile.data.ocr.PayslipPhotoAnalysisResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PayslipReviewViewModelTest {

    private val targetContext: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val captureDir: File
        get() = File(targetContext.cacheDir, "payslip_capture")

    @Test
    fun submitCapture_currentBorrower_transitionsReadingToReady_discardsCapture_andRejectsDuplicate() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        val gate = CompletableDeferred<PayslipPhotoAnalysisResult>()
        val analyzeCalls = AtomicInteger(0)
        val expectedResult = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("3200.00"),
            totalDeductions = BigDecimal("640.00"),
            payFrequency = PayslipPayFrequency.MONTHLY,
        )

        val firstCapture = createSyntheticCapture()
        val duplicateCapture = createSyntheticCapture()

        try {
            val viewModel = onMain {
                createViewModel(store, sessions) {
                    analyzeCalls.incrementAndGet()
                    gate.await()
                }
            }
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)

            onMain { viewModel.submitCapture(borrowerA1, firstCapture) }
            assertEquals(PayslipReviewState.Reading(owner = borrowerA1), viewModel.state.value)
            assertEquals(1, analyzeCalls.get())

            // Duplicate submission while reading must be rejected and discarded without interrupting.
            onMain { viewModel.submitCapture(borrowerA1, duplicateCapture) }
            assertFalse(duplicateCapture.file.exists())
            assertEquals(1, analyzeCalls.get())
            assertEquals(PayslipReviewState.Reading(owner = borrowerA1), viewModel.state.value)

            onMain { gate.complete(expectedResult) }
            onMain { }

            assertEquals(
                PayslipReviewState.Ready(owner = borrowerA1, result = expectedResult),
                viewModel.state.value,
            )
            assertFalse(firstCapture.file.exists())
        } finally {
            firstCapture.discard()
            duplicateCapture.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun dismiss_cancelsInFlight_preservesCancellation_andIgnoresLateResultAfterReopen() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val otherKey = SessionKey(uid = "borrower-b", generation = 2L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        val firstGate = CompletableDeferred<PayslipPhotoAnalysisResult>()
        val secondGate = CompletableDeferred<PayslipPhotoAnalysisResult>()
        val firstObservedCancel = AtomicBoolean(false)
        val callCount = AtomicInteger(0)

        val staleResult = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("1111.00"),
            payFrequency = PayslipPayFrequency.WEEKLY,
        )
        val freshResult = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("4500.00"),
            totalDeductions = BigDecimal("900.00"),
            payFrequency = PayslipPayFrequency.MONTHLY,
        )

        val firstCapture = createSyntheticCapture()
        val secondCapture = createSyntheticCapture()

        try {
            val viewModel = onMain {
                createViewModel(store, sessions) {
                    val call = callCount.incrementAndGet()
                    if (call == 1) {
                        try {
                            firstGate.await()
                        } catch (_: CancellationException) {
                            firstObservedCancel.set(true)
                            // Simulate a late reply returning after cancellation/dismiss.
                            withContext(NonCancellable) {
                                staleResult
                            }
                        }
                    } else {
                        secondGate.await()
                    }
                }
            }

            onMain { viewModel.submitCapture(borrowerA1, firstCapture) }
            assertEquals(PayslipReviewState.Reading(owner = borrowerA1), viewModel.state.value)

            // Wrong owner dismiss cannot cancel active borrower's analysis.
            onMain { viewModel.dismiss(otherKey) }
            assertEquals(PayslipReviewState.Reading(owner = borrowerA1), viewModel.state.value)
            assertFalse(firstObservedCancel.get())

            // Current owner dismiss cancels analysis, clears state to Idle (not Failed), and discards file.
            onMain { viewModel.dismiss(borrowerA1) }
            onMain { }
            assertTrue(firstObservedCancel.get())
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)
            assertFalse(firstCapture.file.exists())

            // Reopen with a new capture; late result from first request must never publish.
            onMain { viewModel.submitCapture(borrowerA1, secondCapture) }
            assertEquals(PayslipReviewState.Reading(owner = borrowerA1), viewModel.state.value)

            onMain { secondGate.complete(freshResult) }
            onMain { }
            assertEquals(
                PayslipReviewState.Ready(owner = borrowerA1, result = freshResult),
                viewModel.state.value,
            )
            assertFalse(secondCapture.file.exists())

            onMain { viewModel.dismiss(borrowerA1) }
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)
        } finally {
            firstCapture.discard()
            secondCapture.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun sessionSwitch_cancelsAndClears_blocksLateResult_andHandlesSameUidNewGeneration() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val borrowerB2 = SessionKey(uid = "borrower-b", generation = 2L)
        val borrowerB3 = SessionKey(uid = "borrower-b", generation = 3L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        val firstGate = CompletableDeferred<PayslipPhotoAnalysisResult>()
        val secondGate = CompletableDeferred<PayslipPhotoAnalysisResult>()
        val callCount = AtomicInteger(0)

        val firstCapture = createSyntheticCapture()
        val secondCapture = createSyntheticCapture()
        val b2Result = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("2800.00"),
            payFrequency = PayslipPayFrequency.MONTHLY,
        )

        try {
            val viewModel = onMain {
                createViewModel(store, sessions) {
                    val call = callCount.incrementAndGet()
                    if (call == 1) {
                        try {
                            firstGate.await()
                        } catch (_: CancellationException) {
                            withContext(NonCancellable) {
                                PayslipPhotoAnalysisResult(grossPay = BigDecimal("9999.00"))
                            }
                        }
                    } else {
                        secondGate.await()
                    }
                }
            }

            onMain { viewModel.submitCapture(borrowerA1, firstCapture) }
            assertEquals(PayslipReviewState.Reading(owner = borrowerA1), viewModel.state.value)

            // Switch to a different borrower account while reading.
            onMain { sessions.value = authenticatedSession(borrowerB2, BackendRole.BORROWER) }
            onMain { }

            assertEquals(PayslipReviewState.Idle, viewModel.state.value)
            assertFalse(firstCapture.file.exists())

            // New borrower completes a review cleanly.
            onMain { viewModel.submitCapture(borrowerB2, secondCapture) }
            assertEquals(PayslipReviewState.Reading(owner = borrowerB2), viewModel.state.value)
            onMain { secondGate.complete(b2Result) }
            onMain { }
            assertEquals(
                PayslipReviewState.Ready(owner = borrowerB2, result = b2Result),
                viewModel.state.value,
            )
            assertFalse(secondCapture.file.exists())

            // Same UID with a new session generation must clear the published Ready state.
            onMain { sessions.value = authenticatedSession(borrowerB3, BackendRole.BORROWER) }
            onMain { }
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)
        } finally {
            firstCapture.discard()
            secondCapture.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun submitCapture_rejectsNonBorrower_nonAuthenticated_andStaleKeys_withoutLeakingFiles() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val borrowerA2 = SessionKey(uid = "borrower-a", generation = 2L)
        val brokerB1 = SessionKey(uid = "broker-b", generation = 1L)
        val underwriterC1 = SessionKey(uid = "underwriter-c", generation = 1L)

        val sessions = MutableStateFlow<SessionState>(SessionState.SignedOut)
        val store = ViewModelStore()
        val analyzeCalls = AtomicInteger(0)
        val createdCaptures = mutableListOf<PayslipCapture>()

        try {
            val viewModel = onMain {
                createViewModel(store, sessions) {
                    analyzeCalls.incrementAndGet()
                    PayslipPhotoAnalysisResult()
                }
            }
            val before = snapshotCaptureFiles()

            fun submitRejected(key: SessionKey) {
                val capture = createSyntheticCapture()
                createdCaptures += capture
                assertTrue(capture.file.isFile)
                onMain { viewModel.submitCapture(key, capture) }
                assertFalse(capture.file.exists())
                assertEquals(PayslipReviewState.Idle, viewModel.state.value)
            }

            submitRejected(borrowerA1)

            onMain { sessions.value = SessionState.Establishing("attempt-1") }
            submitRejected(borrowerA1)

            onMain { sessions.value = SessionState.Restoring("attempt-2") }
            submitRejected(borrowerA1)

            onMain { sessions.value = authenticatedSession(brokerB1, BackendRole.BROKER) }
            submitRejected(brokerB1)

            onMain { sessions.value = authenticatedSession(underwriterC1, BackendRole.UNDERWRITER) }
            submitRejected(underwriterC1)

            onMain { sessions.value = authenticatedSession(borrowerA1, BackendRole.BORROWER) }
            submitRejected(borrowerA2)
            submitRejected(brokerB1)

            assertEquals(0, analyzeCalls.get())
            assertEquals(before, snapshotCaptureFiles())
        } finally {
            createdCaptures.forEach { it.discard() }
            onMain { store.clear() }
        }
    }

    @Test
    fun submitCapture_nonCancelException_entersFailed_andDiscardsCapture() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        val capture = createSyntheticCapture()

        try {
            val viewModel = onMain {
                createViewModel(store, sessions) {
                    throw IOException("raw-ocr-error-must-not-publish")
                }
            }

            onMain { viewModel.submitCapture(borrowerA1, capture) }
            onMain { }

            assertEquals(PayslipReviewState.Failed(owner = borrowerA1), viewModel.state.value)
            assertFalse(capture.file.exists())

            onMain { viewModel.dismiss(borrowerA1) }
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)
        } finally {
            capture.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun onCleared_cancelsInFlight_andDiscardsCapture() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        val gate = CompletableDeferred<PayslipPhotoAnalysisResult>()
        val capture = createSyntheticCapture()

        try {
            val viewModel = onMain {
                createViewModel(store, sessions) {
                    gate.await()
                }
            }

            onMain { viewModel.submitCapture(borrowerA1, capture) }
            assertEquals(PayslipReviewState.Reading(owner = borrowerA1), viewModel.state.value)

            onMain { store.clear() }
            onMain { }

            assertFalse(capture.file.exists())
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)
        } finally {
            capture.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun submitCapture_immediateDismissOnReading_cancelsBeforeStart_discardsFile_andEndsIdle() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        val analyzeCalls = AtomicInteger(0)
        val observedReading = AtomicBoolean(false)
        val observedReady = AtomicBoolean(false)
        val capture = createSyntheticCapture()
        val observerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

        try {
            val viewModel = onMain {
                createViewModel(store, sessions) {
                    analyzeCalls.incrementAndGet()
                    PayslipPhotoAnalysisResult(
                        grossPay = BigDecimal("3500.00"),
                        payFrequency = PayslipPayFrequency.MONTHLY,
                    )
                }
            }

            onMain {
                observerScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    viewModel.state.collect { state ->
                        when (state) {
                            is PayslipReviewState.Reading -> {
                                if (state.owner == borrowerA1) {
                                    observedReading.set(true)
                                    viewModel.dismiss(borrowerA1)
                                }
                            }
                            is PayslipReviewState.Ready -> observedReady.set(true)
                            PayslipReviewState.Idle,
                            is PayslipReviewState.Failed,
                            -> Unit
                        }
                    }
                }
            }

            onMain { viewModel.submitCapture(borrowerA1, capture) }
            onMain { }

            assertTrue(observedReading.get())
            assertFalse(observedReady.get())
            assertEquals(0, analyzeCalls.get())
            assertFalse(capture.file.exists())
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)
        } finally {
            observerScope.cancel()
            capture.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun consumeReady_firstConsumeSucceeds_andSameProposalCannotBeConsumedTwice() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        val expectedResult = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("3600.00"),
            totalDeductions = BigDecimal("720.00"),
            payFrequency = PayslipPayFrequency.MONTHLY,
        )
        val capture = createSyntheticCapture()

        try {
            val viewModel = onMain {
                createViewModel(store, sessions) { expectedResult }
            }

            onMain { viewModel.submitCapture(borrowerA1, capture) }
            onMain { }

            val ready = viewModel.state.value as PayslipReviewState.Ready
            assertEquals(PayslipReviewState.Ready(owner = borrowerA1, result = expectedResult), ready)

            val firstConsume = onMain { viewModel.consumeReady(borrowerA1, ready) }
            assertEquals(expectedResult, firstConsume)
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)

            val secondConsume = onMain { viewModel.consumeReady(borrowerA1, ready) }
            assertNull(secondConsume)
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)
        } finally {
            capture.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun consumeReady_staleExpectedReady_cannotClearNewerResultForSameKey() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        val callCount = AtomicInteger(0)
        val firstResult = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("3000.00"),
            payFrequency = PayslipPayFrequency.MONTHLY,
        )
        val secondResult = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("4200.00"),
            totalDeductions = BigDecimal("840.00"),
            payFrequency = PayslipPayFrequency.MONTHLY,
        )
        val firstCapture = createSyntheticCapture()
        val secondCapture = createSyntheticCapture()
        val thirdCapture = createSyntheticCapture()

        try {
            val viewModel = onMain {
                createViewModel(store, sessions) {
                    when (callCount.incrementAndGet()) {
                        1 -> firstResult
                        else -> secondResult
                    }
                }
            }

            onMain { viewModel.submitCapture(borrowerA1, firstCapture) }
            onMain { }
            val firstReady = viewModel.state.value as PayslipReviewState.Ready

            // Newer scan for same key replaces Ready with a different result.
            onMain { viewModel.submitCapture(borrowerA1, secondCapture) }
            onMain { }
            val secondReady = viewModel.state.value as PayslipReviewState.Ready
            assertNotSame(firstReady, secondReady)

            assertNull(onMain { viewModel.consumeReady(borrowerA1, firstReady) })
            assertSame(secondReady, viewModel.state.value)

            // Newer scan for same key with an identical payload still has a distinct Ready instance.
            onMain { viewModel.submitCapture(borrowerA1, thirdCapture) }
            onMain { }
            val thirdReady = viewModel.state.value as PayslipReviewState.Ready
            assertEquals(secondReady, thirdReady)
            assertNotSame(secondReady, thirdReady)

            assertNull(onMain { viewModel.consumeReady(borrowerA1, secondReady) })
            assertSame(thirdReady, viewModel.state.value)

            val consumed = onMain { viewModel.consumeReady(borrowerA1, thirdReady) }
            assertEquals(secondResult, consumed)
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)
        } finally {
            firstCapture.discard()
            secondCapture.discard()
            thirdCapture.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun consumeReady_invalidSession_rejected_andCannotClearOtherBorrowersReady() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val borrowerB2 = SessionKey(uid = "borrower-b", generation = 2L)
        val borrowerB3 = SessionKey(uid = "borrower-b", generation = 3L)
        val brokerC1 = SessionKey(uid = "broker-c", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        val resultA = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("2900.00"),
            payFrequency = PayslipPayFrequency.MONTHLY,
        )
        val resultB = PayslipPhotoAnalysisResult(
            grossPay = BigDecimal("5100.00"),
            payFrequency = PayslipPayFrequency.MONTHLY,
        )
        val callCount = AtomicInteger(0)
        val captureA = createSyntheticCapture()
        val captureB = createSyntheticCapture()

        try {
            val viewModel = onMain {
                createViewModel(store, sessions) {
                    if (callCount.incrementAndGet() == 1) resultA else resultB
                }
            }

            onMain { viewModel.submitCapture(borrowerA1, captureA) }
            onMain { }
            val readyA1 = viewModel.state.value as PayslipReviewState.Ready

            // Wrong key while borrowerA1 is active must be rejected without clearing readyA1.
            assertNull(onMain { viewModel.consumeReady(borrowerB2, readyA1) })
            assertSame(readyA1, viewModel.state.value)

            // Signed-out session rejects consume and clears stale state.
            onMain { sessions.value = SessionState.SignedOut }
            assertNull(onMain { viewModel.consumeReady(borrowerA1, readyA1) })
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)

            // Non-borrower session rejects consume.
            onMain { sessions.value = authenticatedSession(brokerC1, BackendRole.BROKER) }
            assertNull(onMain { viewModel.consumeReady(brokerC1, readyA1) })
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)

            // Active borrowerB2 obtains a Ready result; stale borrowerA1 cannot consume or clear it.
            onMain { sessions.value = authenticatedSession(borrowerB2, BackendRole.BORROWER) }
            onMain { viewModel.submitCapture(borrowerB2, captureB) }
            onMain { }
            val readyB2 = viewModel.state.value as PayslipReviewState.Ready

            assertNull(onMain { viewModel.consumeReady(borrowerA1, readyA1) })
            assertNull(onMain { viewModel.consumeReady(borrowerA1, readyB2) })
            assertSame(readyB2, viewModel.state.value)

            // Same UID with a newer session generation rejects stale borrowerB2 consume.
            onMain { sessions.value = authenticatedSession(borrowerB3, BackendRole.BORROWER) }
            assertNull(onMain { viewModel.consumeReady(borrowerB2, readyB2) })
            assertEquals(PayslipReviewState.Idle, viewModel.state.value)
        } finally {
            captureA.discard()
            captureB.discard()
            onMain { store.clear() }
        }
    }

    private fun createViewModel(
        store: ViewModelStore,
        sessions: StateFlow<SessionState>,
        analyzeCapture: suspend (PayslipCapture) -> PayslipPhotoAnalysisResult,
    ): PayslipReviewViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return PayslipReviewViewModel(sessions, analyzeCapture) as T
            }
        }
        return ViewModelProvider(store, factory)[PayslipReviewViewModel::class.java]
    }

    private fun createSyntheticCapture(): PayslipCapture {
        val capture = PayslipCapture.create(targetContext)
        capture.file.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))
        return capture
    }

    private fun authenticatedSession(
        key: SessionKey,
        role: BackendRole,
    ): SessionState.Authenticated = SessionState.Authenticated(
        key = key,
        uid = key.uid,
        email = "${key.uid}@example.test",
        role = role,
    )

    private fun snapshotCaptureFiles(): Set<File> =
        captureDir.listFiles()?.toSet().orEmpty()

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        var failure: Throwable? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try {
                result = block()
            } catch (t: Throwable) {
                failure = t
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
