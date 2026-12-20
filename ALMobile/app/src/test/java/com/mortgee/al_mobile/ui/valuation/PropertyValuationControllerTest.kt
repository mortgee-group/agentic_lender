package com.mortgee.al_mobile.ui.valuation

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.PropertyValuationRequestDto
import com.mortgee.al_mobile.data.repository.PropertyValuationResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PropertyValuationControllerTest {

    private data class RecordedCall(
        val owner: SessionKey,
        val request: PropertyValuationRequestDto,
        val deferred: CompletableDeferred<PropertyValuationResult> = CompletableDeferred(),
        var cancelled: Boolean = false,
    )

    private class FakeEstimator {
        val calls = mutableListOf<RecordedCall>()

        suspend fun estimate(
            owner: SessionKey,
            request: PropertyValuationRequestDto,
        ): PropertyValuationResult {
            val call = RecordedCall(owner = owner, request = request)
            calls += call
            return try {
                call.deferred.await()
            } catch (e: CancellationException) {
                call.cancelled = true
                throw e
            }
        }
    }

    private fun borrowerSession(
        uid: String = "borrower-1",
        generation: Long = 1L,
        role: BackendRole = BackendRole.BORROWER,
        keyUid: String = uid,
    ): SessionState.Authenticated = SessionState.Authenticated(
        key = SessionKey(uid = keyUid, generation = generation),
        uid = uid,
        email = "$uid@example.com",
        role = role,
    )

    private fun populateValidForm(controller: PropertyValuationController): PropertyValuationForm {
        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.COUNTY, "Dublin")
        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.FLOOR_AREA, "120")
        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.BEDROOMS, "3")
        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.BATHROOMS, "2")
        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.YEAR_BUILT, "2010")
        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.PROPERTY_TYPE, "APARTMENT")
        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.BER_RATING, "B2")
        return controller.visibleState().form
    }

    @Test
    fun validFormSubmitsExactRequestAndOwnerAndPublishesEstimate() = runTest {
        val session = borrowerSession()
        val sessionFlow = MutableStateFlow<SessionState>(session)
        val estimator = FakeEstimator()
        val controller = PropertyValuationController(backgroundScope, sessionFlow, estimator::estimate)

        val form = populateValidForm(controller)
        assertEquals("Dublin", form.county)
        assertEquals("120", form.floorArea)
        assertEquals("B2", form.berRating)

        val expectedRequest = (validatePropertyValuation(form) as PropertyValuationValidation.Valid).request
        controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
        runCurrent()

        assertEquals(PropertyValuationStatus.Loading, controller.visibleState().status)
        assertEquals(1, estimator.calls.size)
        assertEquals(session.key, estimator.calls[0].owner)
        assertEquals(expectedRequest, estimator.calls[0].request)

        estimator.calls[0].deferred.complete(PropertyValuationResult.Success(session.key, 425000.0))
        runCurrent()

        val finalState = controller.visibleState()
        assertEquals(PropertyValuationStatus.IndicativeEstimate(425000.0), finalState.status)
        assertTrue(finalState.fieldErrors.isEmpty())
        assertEquals(session.key, finalState.owner)
    }

    @Test
    fun duplicateSubmitWhileLoadingSendsOnlyOneRequest() = runTest {
        val session = borrowerSession()
        val sessionFlow = MutableStateFlow<SessionState>(session)
        val estimator = FakeEstimator()
        val controller = PropertyValuationController(backgroundScope, sessionFlow, estimator::estimate)

        populateValidForm(controller)
        controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
        controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
        runCurrent()

        assertEquals(1, estimator.calls.size)
        assertEquals(PropertyValuationStatus.Loading, controller.visibleState().status)

        estimator.calls[0].deferred.complete(PropertyValuationResult.Success(session.key, 390000.0))
        runCurrent()
        assertEquals(PropertyValuationStatus.IndicativeEstimate(390000.0), controller.visibleState().status)
    }

    @Test
    fun invalidFormSendsNoRequestAndPreservesRawInput() = runTest {
        val sessionFlow = MutableStateFlow<SessionState>(borrowerSession())
        val estimator = FakeEstimator()
        val controller = PropertyValuationController(backgroundScope, sessionFlow, estimator::estimate)

        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.FLOOR_AREA, "  not-a-number  ")
        controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
        runCurrent()

        assertEquals(0, estimator.calls.size)
        val state = controller.visibleState()
        assertEquals("  not-a-number  ", state.form.floorArea)
        assertEquals(PropertyValuationStatus.Invalid, state.status)
        assertTrue(state.fieldErrors.isNotEmpty())
    }

    @Test
    fun retryableFailureRequiresExplicitManualRetryAndDoesNotLoop() = runTest {
        val session = borrowerSession()
        val sessionFlow = MutableStateFlow<SessionState>(session)
        val estimator = FakeEstimator()
        val controller = PropertyValuationController(backgroundScope, sessionFlow, estimator::estimate)

        populateValidForm(controller)
        controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
        runCurrent()
        estimator.calls[0].deferred.complete(PropertyValuationResult.Retryable)
        runCurrent()

        assertEquals(PropertyValuationStatus.Retryable, controller.visibleState().status)
        assertEquals(1, estimator.calls.size)

        controller.retry(controller.visibleState().owner ?: SessionKey("stale", 1L))
        runCurrent()
        assertEquals(2, estimator.calls.size)
        assertEquals(PropertyValuationStatus.Loading, controller.visibleState().status)

        estimator.calls[1].deferred.complete(PropertyValuationResult.Success(session.key, 440000.0))
        runCurrent()
        assertEquals(PropertyValuationStatus.IndicativeEstimate(440000.0), controller.visibleState().status)

        controller.retry(controller.visibleState().owner ?: SessionKey("stale", 1L))
        runCurrent()
        assertEquals(2, estimator.calls.size)
    }

    @Test
    fun draftEditClearsPreviousEstimateAndRetiresInFlightEvenWhenChangedBack() = runTest {
        val session = borrowerSession()
        val sessionFlow = MutableStateFlow<SessionState>(session)
        val estimator = FakeEstimator()
        val controller = PropertyValuationController(backgroundScope, sessionFlow, estimator::estimate)

        populateValidForm(controller)
        controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
        runCurrent()
        estimator.calls[0].deferred.complete(PropertyValuationResult.Success(session.key, 410000.0))
        runCurrent()
        assertEquals(PropertyValuationStatus.IndicativeEstimate(410000.0), controller.visibleState().status)

        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.COUNTY, "Cork")
        assertEquals(PropertyValuationStatus.Idle, controller.visibleState().status)

        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.COUNTY, "Dublin")
        controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
        runCurrent()
        assertEquals(2, estimator.calls.size)
        assertEquals(PropertyValuationStatus.Loading, controller.visibleState().status)

        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.COUNTY, "Galway")
        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.COUNTY, "Dublin")
        runCurrent()

        assertTrue(estimator.calls[1].cancelled)
        estimator.calls[1].deferred.complete(PropertyValuationResult.Success(session.key, 999999.0))
        runCurrent()
        assertEquals(PropertyValuationStatus.Idle, controller.visibleState().status)
    }

    @Test
    fun sessionGenerationAndAccountChangeCancelsInFlightAndVisibleStateHidesStaleBeforeCollector() = runTest {
        val initial = borrowerSession(uid = "borrower-1", generation = 1L)
        val sessionFlow = MutableStateFlow<SessionState>(initial)
        val estimator = FakeEstimator()
        val controller = PropertyValuationController(backgroundScope, sessionFlow, estimator::estimate)

        populateValidForm(controller)
        controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
        runCurrent()
        assertEquals(1, estimator.calls.size)

        val rotated = borrowerSession(uid = "borrower-1", generation = 2L)
        sessionFlow.value = rotated

        val visibleBeforeCollector = controller.visibleState()
        assertEquals(rotated.key, visibleBeforeCollector.owner)
        assertEquals(PropertyValuationForm(), visibleBeforeCollector.form)
        assertEquals(PropertyValuationStatus.Idle, visibleBeforeCollector.status)

        runCurrent()
        assertTrue(estimator.calls[0].cancelled)
        assertEquals(rotated.key, controller.state.value.owner)
        assertEquals(PropertyValuationForm(), controller.state.value.form)
        assertEquals(PropertyValuationStatus.Idle, controller.state.value.status)

        val otherAccount = borrowerSession(uid = "borrower-2", generation = 1L)
        sessionFlow.value = otherAccount
        val visibleOtherBeforeCollector = controller.visibleState()
        assertEquals(otherAccount.key, visibleOtherBeforeCollector.owner)
        assertEquals(PropertyValuationForm(), visibleOtherBeforeCollector.form)
        runCurrent()
        assertEquals(otherAccount.key, controller.state.value.owner)

        sessionFlow.value = borrowerSession(uid = "borrower-2", generation = 1L, role = BackendRole.BROKER)
        val visibleUntrustedBeforeCollector = controller.visibleState()
        assertNull(visibleUntrustedBeforeCollector.owner)
        assertEquals(PropertyValuationStatus.Unauthenticated, visibleUntrustedBeforeCollector.status)
    }

    @Test
    fun staleOwnerCallbacksCannotEditOrSubmitAfterAccountChange() = runTest {
        val old = borrowerSession()
        val sessions = MutableStateFlow<SessionState>(old)
        val estimator = FakeEstimator()
        val controller = PropertyValuationController(backgroundScope, sessions, estimator::estimate)
        populateValidForm(controller)
        val replacement = borrowerSession(uid = "replacement", generation = 2L)
        sessions.value = replacement
        runCurrent()
        controller.edit(old.key, ValuationField.COUNTY, "Dublin")
        controller.submit(old.key)
        controller.retry(old.key)
        runCurrent()
        assertEquals(0, estimator.calls.size)
        assertEquals(PropertyValuationForm(), controller.visibleState().form)
        assertEquals(replacement.key, controller.visibleState().owner)
    }

    @Test
    fun closeCancelsInFlightAndObserverBlanksStateAndBlocksSubsequentActions() = runTest {
        val session = borrowerSession()
        val sessionFlow = MutableStateFlow<SessionState>(session)
        val estimator = FakeEstimator()
        val controller = PropertyValuationController(backgroundScope, sessionFlow, estimator::estimate)

        populateValidForm(controller)
        controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
        runCurrent()
        assertEquals(1, estimator.calls.size)

        controller.close()
        runCurrent()

        assertTrue(estimator.calls[0].cancelled)
        assertNull(controller.state.value.owner)
        assertEquals(PropertyValuationForm(), controller.state.value.form)
        assertEquals(PropertyValuationStatus.Idle, controller.state.value.status)

        controller.edit(controller.visibleState().owner ?: SessionKey("stale", 1L), ValuationField.COUNTY, "Dublin")
        controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
        sessionFlow.value = borrowerSession(uid = "borrower-2", generation = 2L)
        runCurrent()

        assertEquals(1, estimator.calls.size)
        assertNull(controller.visibleState().owner)
        assertEquals(PropertyValuationForm(), controller.visibleState().form)
    }

    @Test
    fun typedFailuresMapDistinctlyWithoutFakeEstimate() = runTest {
        val cases = listOf(
            PropertyValuationResult.Denied to PropertyValuationStatus.Denied,
            PropertyValuationResult.Unavailable to PropertyValuationStatus.Unavailable,
            PropertyValuationResult.Unauthenticated to PropertyValuationStatus.Unauthenticated,
            PropertyValuationResult.Invalid to PropertyValuationStatus.Invalid,
            PropertyValuationResult.Stale to PropertyValuationStatus.Idle,
        )

        for ((result, expectedStatus) in cases) {
            val session = borrowerSession()
            val sessionFlow = MutableStateFlow<SessionState>(session)
            val estimator = FakeEstimator()
            val controller = PropertyValuationController(backgroundScope, sessionFlow, estimator::estimate)

            populateValidForm(controller)
            controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
            runCurrent()
            estimator.calls.last().deferred.complete(result)
            runCurrent()

            assertEquals(expectedStatus, controller.visibleState().status)
            controller.close()
        }
    }

    @Test
    fun nonFiniteNonPositiveOrForeignOwnerSuccessIsRejected() = runTest {
        val session = borrowerSession(uid = "borrower-1", generation = 1L)
        val badSuccesses = listOf(
            PropertyValuationResult.Success(session.key, Double.NaN),
            PropertyValuationResult.Success(session.key, Double.POSITIVE_INFINITY),
            PropertyValuationResult.Success(session.key, 0.0),
            PropertyValuationResult.Success(session.key, -1000.0),
            PropertyValuationResult.Success(SessionKey("borrower-2", 1L), 400000.0),
            PropertyValuationResult.Success(SessionKey("borrower-1", 2L), 400000.0),
        )

        for (badResult in badSuccesses) {
            val sessionFlow = MutableStateFlow<SessionState>(session)
            val estimator = FakeEstimator()
            val controller = PropertyValuationController(backgroundScope, sessionFlow, estimator::estimate)

            populateValidForm(controller)
            controller.submit(controller.visibleState().owner ?: SessionKey("stale", 1L))
            runCurrent()
            assertNotNull(estimator.calls.lastOrNull())
            estimator.calls.last().deferred.complete(badResult)
            runCurrent()

            assertEquals(PropertyValuationStatus.Unavailable, controller.visibleState().status)
            controller.close()
        }
    }
}
