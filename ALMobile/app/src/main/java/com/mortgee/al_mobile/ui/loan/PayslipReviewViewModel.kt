package com.mortgee.al_mobile.ui.loan

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.ocr.PayslipCapture
import com.mortgee.al_mobile.data.ocr.PayslipPhotoAnalysisResult
import com.mortgee.al_mobile.data.ocr.PayslipPhotoAnalyzer
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal sealed interface PayslipReviewState {
    data object Idle : PayslipReviewState

    data class Reading(
        val owner: SessionKey,
    ) : PayslipReviewState

    data class Ready(
        val owner: SessionKey,
        val result: PayslipPhotoAnalysisResult,
    ) : PayslipReviewState

    data class Failed(
        val owner: SessionKey,
    ) : PayslipReviewState
}

@HiltViewModel
class PayslipReviewViewModel internal constructor(
    private val sessions: StateFlow<SessionState>,
    private val analyzeCapture: suspend (PayslipCapture) -> PayslipPhotoAnalysisResult,
) : ViewModel() {

    @Inject
    constructor(
        owner: SessionOwner,
    ) : this(
        sessions = owner.sessionState,
        analyzeCapture = PayslipPhotoAnalyzer()::analyze,
    )

    private class InFlightAnalysis(
        val owner: SessionKey,
        val job: Job,
    )

    private val _state = MutableStateFlow<PayslipReviewState>(PayslipReviewState.Idle)
    internal val state: StateFlow<PayslipReviewState> = _state.asStateFlow()

    private var inFlight: InFlightAnalysis? = null

    init {
        viewModelScope.launch {
            sessions.collect {
                clearIfSessionMismatched()
            }
        }
    }

    @MainThread
    fun submitCapture(key: SessionKey, ownedCapture: PayslipCapture) {
        clearIfSessionMismatched()
        if (!isCurrent(key) || inFlight != null || !viewModelScope.isActive) {
            ownedCapture.discard()
            return
        }

        lateinit var request: InFlightAnalysis
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = analyzeCapture(ownedCapture)
                if (isActiveInFlight(request)) {
                    inFlight = null
                    _state.value = PayslipReviewState.Ready(owner = key, result = result)
                }
            } catch (e: CancellationException) {
                if (inFlight === request) {
                    inFlight = null
                    _state.value = PayslipReviewState.Idle
                }
                throw e
            } catch (_: Exception) {
                if (isActiveInFlight(request)) {
                    inFlight = null
                    _state.value = PayslipReviewState.Failed(owner = key)
                }
            } finally {
                ownedCapture.discard()
            }
        }
        job.invokeOnCompletion {
            ownedCapture.discard()
        }
        request = InFlightAnalysis(owner = key, job = job)
        inFlight = request
        _state.value = PayslipReviewState.Reading(owner = key)
        if (isActiveInFlight(request)) {
            job.start()
        } else {
            if (inFlight === request) {
                inFlight = null
            }
            job.cancel()
            clearIfSessionMismatched()
        }
    }

    @MainThread
    internal fun consumeReady(
        key: SessionKey,
        expectedReady: PayslipReviewState.Ready,
    ): PayslipPhotoAnalysisResult? {
        clearIfSessionMismatched()
        if (!isCurrent(key)) {
            return null
        }
        val current = _state.value
        if (current !== expectedReady || expectedReady.owner != key) {
            return null
        }
        _state.value = PayslipReviewState.Idle
        return expectedReady.result
    }

    @MainThread
    fun dismiss(key: SessionKey) {
        clearIfSessionMismatched()
        if (inFlight?.owner == key) {
            cancelInFlight()
        }
        if (_state.value.ownerOrNull == key) {
            _state.value = PayslipReviewState.Idle
        }
    }

    override fun onCleared() {
        cancelInFlight()
        _state.value = PayslipReviewState.Idle
        super.onCleared()
    }

    private fun clearIfSessionMismatched() {
        val active = inFlight
        if (active != null && !isCurrent(active.owner)) {
            cancelInFlight()
        }
        val stateOwner = _state.value.ownerOrNull
        if (stateOwner != null && !isCurrent(stateOwner)) {
            _state.value = PayslipReviewState.Idle
        }
    }

    private fun cancelInFlight() {
        val active = inFlight ?: return
        inFlight = null
        active.job.cancel()
    }

    private fun isActiveInFlight(request: InFlightAnalysis): Boolean =
        inFlight === request && isCurrent(request.owner)

    private fun isCurrent(key: SessionKey?): Boolean {
        val current = sessions.value as? SessionState.Authenticated ?: return false
        return key != null && current.role == BackendRole.BORROWER && current.key == key
    }

    private val PayslipReviewState.ownerOrNull: SessionKey?
        get() = when (this) {
            PayslipReviewState.Idle -> null
            is PayslipReviewState.Reading -> owner
            is PayslipReviewState.Ready -> owner
            is PayslipReviewState.Failed -> owner
        }
}
