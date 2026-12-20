package com.mortgee.al_mobile.ui.valuation

import androidx.annotation.MainThread
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.repository.ApiPropertyValuationRepository
import com.mortgee.al_mobile.data.network.PropertyValuationRequestDto
import com.mortgee.al_mobile.data.repository.PropertyValuationResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface PropertyValuationStatus {
    data object Idle : PropertyValuationStatus
    data object Loading : PropertyValuationStatus
    data class IndicativeEstimate(val eur: Double) : PropertyValuationStatus
    data object Invalid : PropertyValuationStatus
    data object Unauthenticated : PropertyValuationStatus
    data object Denied : PropertyValuationStatus
    data object Retryable : PropertyValuationStatus
    data object Unavailable : PropertyValuationStatus
}

data class PropertyValuationUiState(
    val owner: SessionKey? = null,
    val form: PropertyValuationForm = PropertyValuationForm(),
    val fieldErrors: Map<ValuationField, String> = emptyMap(),
    val status: PropertyValuationStatus = PropertyValuationStatus.Idle,
)

class PropertyValuationController(
    private val scope: CoroutineScope,
    private val sessionState: StateFlow<SessionState>,
    private val estimate: suspend (SessionKey, PropertyValuationRequestDto) -> PropertyValuationResult,
) {
    constructor(
        scope: CoroutineScope,
        sessionOwner: SessionOwner,
        repository: ApiPropertyValuationRepository,
    ) : this(
        scope = scope,
        sessionState = sessionOwner.sessionState,
        estimate = repository::estimate,
    )

    private val _state = MutableStateFlow(blankStateFor(sessionState.value.trustedBorrowerKeyOrNull()))
    val state: StateFlow<PropertyValuationUiState> = _state.asStateFlow()

    private var inFlightJob: Job? = null
    private var closed: Boolean = false

    private val observerJob: Job = scope.launch {
        sessionState.collect { session ->
            if (closed) return@collect
            reconcileOwner(session.trustedBorrowerKeyOrNull())
        }
    }

    @MainThread
    fun visibleState(): PropertyValuationUiState {
        if (closed) return PropertyValuationUiState()
        val liveOwner = sessionState.value.trustedBorrowerKeyOrNull()
        val current = _state.value
        return if (liveOwner != null && current.owner == liveOwner) {
            current
        } else {
            blankStateFor(liveOwner)
        }
    }

    @MainThread
    fun edit(expectedOwner: SessionKey, field: ValuationField, value: String) {
        if (closed) return
        val previousOwner = _state.value.owner
        val liveOwner = reconcileOwner(sessionState.value.trustedBorrowerKeyOrNull()) ?: return
        if (previousOwner != liveOwner || expectedOwner != liveOwner) return
        val current = _state.value
        val updatedForm = current.form.withField(field, value)
        if (updatedForm == current.form) return

        cancelInFlight()
        _state.value = PropertyValuationUiState(
            owner = liveOwner,
            form = updatedForm,
            fieldErrors = emptyMap(),
            status = PropertyValuationStatus.Idle,
        )
    }

    @MainThread
    fun submit(expectedOwner: SessionKey) {
        if (closed) return
        val previousOwner = _state.value.owner
        val liveOwner = reconcileOwner(sessionState.value.trustedBorrowerKeyOrNull()) ?: return
        if (previousOwner != liveOwner || expectedOwner != liveOwner) return
        if (inFlightJob != null || _state.value.status == PropertyValuationStatus.Loading) return

        startEstimate(liveOwner)
    }

    @MainThread
    fun retry(expectedOwner: SessionKey) {
        if (closed) return
        val previousOwner = _state.value.owner
        val liveOwner = reconcileOwner(sessionState.value.trustedBorrowerKeyOrNull()) ?: return
        if (previousOwner != liveOwner || expectedOwner != liveOwner) return
        if (inFlightJob != null || _state.value.status != PropertyValuationStatus.Retryable) return

        startEstimate(liveOwner)
    }

    @MainThread
    fun close() {
        if (closed) return
        closed = true
        observerJob.cancel()
        cancelInFlight()
        _state.value = PropertyValuationUiState()
    }

    private fun startEstimate(ownerSnapshot: SessionKey) {
        val formSnapshot = _state.value.form
        when (val validation = validatePropertyValuation(formSnapshot)) {
            is PropertyValuationValidation.Invalid -> {
                _state.value = PropertyValuationUiState(
                    owner = ownerSnapshot,
                    form = formSnapshot,
                    fieldErrors = validation.errors,
                    status = PropertyValuationStatus.Invalid,
                )
            }
            is PropertyValuationValidation.Valid -> {
                val request = validation.request
                lateinit var requestJob: Job
                requestJob = scope.launch(start = CoroutineStart.LAZY) {
                    val result = try {
                        estimate(ownerSnapshot, request)
                    } catch (e: CancellationException) {
                        clearLoadingIfStillActive(requestJob, ownerSnapshot, formSnapshot)
                        throw e
                    } catch (_: Exception) {
                        PropertyValuationResult.Unavailable
                    }
                    publishResult(
                        job = requestJob,
                        owner = ownerSnapshot,
                        form = formSnapshot,
                        result = result,
                    )
                }
                inFlightJob = requestJob
                _state.value = PropertyValuationUiState(
                    owner = ownerSnapshot,
                    form = formSnapshot,
                    fieldErrors = emptyMap(),
                    status = PropertyValuationStatus.Loading,
                )
                requestJob.start()
            }
        }
    }

    private fun publishResult(
        job: Job,
        owner: SessionKey,
        form: PropertyValuationForm,
        result: PropertyValuationResult,
    ) {
        if (closed || !job.isActive || inFlightJob !== job) return
        val liveOwner = sessionState.value.trustedBorrowerKeyOrNull()
        val current = _state.value
        if (liveOwner != owner || current.owner != owner || current.form != form) {
            inFlightJob = null
            reconcileOwner(liveOwner)
            return
        }

        inFlightJob = null
        val nextStatus = when (result) {
            is PropertyValuationResult.Success -> {
                if (result.owner == owner &&
                    result.estimateEur.isFinite() &&
                    result.estimateEur > 0.0
                ) {
                    PropertyValuationStatus.IndicativeEstimate(result.estimateEur)
                } else {
                    PropertyValuationStatus.Unavailable
                }
            }
            PropertyValuationResult.Invalid -> PropertyValuationStatus.Invalid
            PropertyValuationResult.Unauthenticated -> PropertyValuationStatus.Unauthenticated
            PropertyValuationResult.Stale -> PropertyValuationStatus.Idle
            PropertyValuationResult.Denied -> PropertyValuationStatus.Denied
            PropertyValuationResult.Retryable -> PropertyValuationStatus.Retryable
            PropertyValuationResult.Unavailable -> PropertyValuationStatus.Unavailable
        }

        _state.value = PropertyValuationUiState(
            owner = owner,
            form = form,
            fieldErrors = emptyMap(),
            status = nextStatus,
        )
    }

    private fun clearLoadingIfStillActive(
        job: Job,
        owner: SessionKey,
        form: PropertyValuationForm,
    ) {
        if (inFlightJob !== job) return
        inFlightJob = null
        if (closed) return
        val liveOwner = sessionState.value.trustedBorrowerKeyOrNull()
        val current = _state.value
        if (liveOwner == owner &&
            current.owner == owner &&
            current.form == form &&
            current.status == PropertyValuationStatus.Loading
        ) {
            _state.value = current.copy(status = PropertyValuationStatus.Idle)
        }
    }

    private fun reconcileOwner(liveOwner: SessionKey?): SessionKey? {
        if (closed) return null
        val current = _state.value
        if (liveOwner == null) {
            val unauth = blankStateFor(null)
            if (inFlightJob != null || current != unauth) {
                cancelInFlight()
                _state.value = unauth
            }
            return null
        }
        if (current.owner != liveOwner) {
            cancelInFlight()
            _state.value = blankStateFor(liveOwner)
        }
        return liveOwner
    }

    private fun cancelInFlight() {
        val active = inFlightJob
        inFlightJob = null
        active?.cancel()
    }
}

private fun SessionState.trustedBorrowerKeyOrNull(): SessionKey? {
    if (this !is SessionState.Authenticated) return null
    if (role != BackendRole.BORROWER) return null
    if (uid.isBlank() || key.uid.isBlank()) return null
    if (key.uid != uid) return null
    if (key.generation <= 0L) return null
    return key
}

private fun blankStateFor(owner: SessionKey?): PropertyValuationUiState =
    if (owner != null) {
        PropertyValuationUiState(
            owner = owner,
            form = PropertyValuationForm(),
            fieldErrors = emptyMap(),
            status = PropertyValuationStatus.Idle,
        )
    } else {
        PropertyValuationUiState(
            owner = null,
            form = PropertyValuationForm(),
            fieldErrors = emptyMap(),
            status = PropertyValuationStatus.Unauthenticated,
        )
    }

private fun PropertyValuationForm.withField(
    field: ValuationField,
    value: String,
): PropertyValuationForm = when (field) {
    ValuationField.COUNTY -> copy(county = value)
    ValuationField.FLOOR_AREA -> copy(floorArea = value)
    ValuationField.BEDROOMS -> copy(bedrooms = value)
    ValuationField.BATHROOMS -> copy(bathrooms = value)
    ValuationField.YEAR_BUILT -> copy(yearBuilt = value)
    ValuationField.PROPERTY_TYPE -> copy(propertyType = value)
    ValuationField.BER_RATING -> copy(berRating = value)
}
